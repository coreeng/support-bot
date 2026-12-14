package com.coreeng.supportbot.github;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.kohsuke.github.authorization.AuthorizationProvider;

/**
 * Resolves a branch and downloads a repository archive over the JDK HTTP client. Unlike hub4j, it
 * hands the archive over as it arrives instead of holding it in memory, gives up after a fixed
 * time, and fails on a rate-limited answer instead of waiting for the limit to reset.
 */
public final class GitHubArchiveClient implements AutoCloseable {

    private static final int MAX_REDIRECTS = 5;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final @Nullable URI apiBase;
    private final AuthorizationProvider authorization;
    private final Timeouts timeouts;
    private final HttpClient http;
    private final ScheduledThreadPoolExecutor deadlines;
    private final ExecutorService credentials;

    public GitHubArchiveClient(String apiBaseUrl, AuthorizationProvider authorization) {
        this(apiBaseUrl, authorization, Timeouts.DEFAULT);
    }

    GitHubArchiveClient(String apiBaseUrl, AuthorizationProvider authorization, Timeouts timeouts) {
        this.apiBase = parseBase(apiBaseUrl);
        this.authorization = authorization;
        this.timeouts = timeouts;
        // Redirects are followed by hand: the archive's redirect leads to another host, which must
        // not get the credentials, and its address must stay out of exception messages.
        this.http = HttpClient.newBuilder()
                .connectTimeout(timeouts.connect())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.deadlines = new ScheduledThreadPoolExecutor(1, daemonThreads("github-archive-deadline"));
        this.deadlines.setRemoveOnCancelPolicy(true);
        this.credentials = Executors.newSingleThreadExecutor(daemonThreads("github-archive-credentials"));
    }

    /**
     * @param connect how long a connection may take to open
     * @param branchLookup how long {@link #getBranchHeadCommit} may take in all
     * @param archiveDownload how long {@link #downloadArchive} may take in all, its reader included
     */
    record Timeouts(Duration connect, Duration branchLookup, Duration archiveDownload) {
        static final Timeouts DEFAULT =
                new Timeouts(Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofMinutes(5));
    }

    /** @throws GitHubApiException on any GitHub API failure, a missing branch included */
    public String getBranchHeadCommit(String repositoryName, String branch) {
        String what = "resolving branch %s@%s".formatted(repositoryName, branch);
        URI uri = endpoint("repos/" + encodePath(repositoryName) + "/branches/" + encodePath(branch));
        try (Exchange exchange = open(
                uri,
                what,
                "Repository or branch not found: %s@%s".formatted(repositoryName, branch),
                timeouts.branchLookup())) {
            JsonNode sha;
            try {
                sha = JSON.readTree(exchange.body()).path("commit").path("sha");
            } catch (IOException e) {
                GitHubApiException connection = exchange.connectionFailure();
                throw connection != null
                        ? connection
                        : failure("GitHub sent an unreadable answer " + what, exchange.redirected(), e);
            }
            if (!sha.isTextual() || sha.asText().isBlank()) {
                throw new GitHubApiException(0, "GitHub returned no commit " + what);
            }
            return sha.asText();
        }
    }

    /**
     * Streams the repository's gzipped tar archive at {@code commit} to {@code reader}, and returns
     * what it returns.
     *
     * @throws GitHubApiException when GitHub refuses the download, the connection fails or the
     *     download takes too long
     * @throws UncheckedIOException wrapping an {@link IOException} the reader threw of its own
     */
    public <T> T downloadArchive(String repositoryName, String commit, GitHubClient.ArchiveReader<T> reader) {
        String what = "downloading archive of %s@%s".formatted(repositoryName, commit);
        URI uri = endpoint("repos/" + encodePath(repositoryName) + "/tarball/" + encodePath(commit));
        try (Exchange exchange = open(
                uri,
                what,
                "Repository or commit not found: %s@%s".formatted(repositoryName, commit),
                timeouts.archiveDownload())) {
            try {
                return reader.read(exchange.body());
            } catch (IOException e) {
                GitHubApiException connection = exchange.connectionFailure();
                throw connection != null ? connection : new UncheckedIOException(e);
            }
        }
    }

    @Override
    public void close() {
        deadlines.shutdownNow();
        credentials.shutdownNow();
        http.shutdownNow();
    }

    private static @Nullable URI parseBase(String apiBaseUrl) {
        try {
            URI base = URI.create(apiBaseUrl.endsWith("/") ? apiBaseUrl : apiBaseUrl + "/");
            return base.getHost() != null && isHttp(base) ? base : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private URI endpoint(String path) {
        if (apiBase == null) {
            throw new GitHubApiException(0, "pr-review-tracking.github.api-base-url is not an http(s) URL");
        }
        return apiBase.resolve(path);
    }

    private Exchange open(URI uri, String what, String notFound, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        Response response = send(uri, what, timeout, deadline);
        int status = response.http().statusCode();
        if (status != 200) {
            closeQuietly(response.http().body());
            throw status == 404
                    ? new GitHubApiException(404, notFound)
                    : new GitHubApiException(status, "GitHub API %d %s".formatted(status, what));
        }
        GuardedBody body = new GuardedBody(response.http().body());
        ScheduledFuture<?> expiry =
                deadlines.schedule(body::expire, Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        return new Exchange(body, expiry, what, timeout, response.redirected());
    }

    private Response send(URI first, String what, Duration timeout, long deadline) {
        URI uri = first;
        for (int redirects = 0; ; redirects++) {
            boolean redirected = redirects > 0;
            HttpRequest.Builder request = HttpRequest.newBuilder(uri).GET();
            if (sameOrigin(uri, first)) {
                request.header("Accept", "application/vnd.github+json");
                String credential = credential(what, timeout, deadline);
                if (credential != null) {
                    request.header("Authorization", credential);
                }
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw timedOut(what, timeout);
            }
            HttpResponse<InputStream> response;
            try {
                response =
                        http.send(request.timeout(Duration.ofNanos(remaining)).build(), BodyHandlers.ofInputStream());
            } catch (IOException e) {
                throw failure("GitHub API call failed " + what, redirected, e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GitHubApiException(0, "Interrupted " + what, e);
            }
            if (!isRedirect(response.statusCode())) {
                return new Response(response, redirected);
            }
            closeQuietly(response.body());
            if (redirects == MAX_REDIRECTS) {
                throw new GitHubApiException(0, "GitHub redirected too many times " + what);
            }
            uri = redirectTarget(uri, response, what);
        }
    }

    private record Response(HttpResponse<InputStream> http, boolean redirected) {}

    /**
     * In GitHub App mode the provider renews its token through hub4j, which neither times out nor
     * returns while rate-limited, so the lookup runs on another thread and is given up on at the
     * deadline.
     */
    private @Nullable String credential(String what, Duration timeout, long deadline) {
        Future<String> lookup = credentials.submit(authorization::getEncodedAuthorization);
        try {
            return lookup.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            lookup.cancel(true);
            throw new GitHubApiException(
                    0, "Timed out after %s getting GitHub credentials %s".formatted(seconds(timeout), what), e);
        } catch (ExecutionException e) {
            throw new GitHubApiException(0, "Could not get GitHub credentials " + what, e);
        } catch (InterruptedException e) {
            lookup.cancel(true);
            Thread.currentThread().interrupt();
            throw new GitHubApiException(0, "Interrupted " + what, e);
        }
    }

    private static URI redirectTarget(URI from, HttpResponse<?> response, String what) {
        URI target = response.headers()
                .firstValue("Location")
                .map(location -> resolve(from, location))
                .orElse(null);
        if (target == null || target.getHost() == null || !isHttp(target)) {
            throw new GitHubApiException(0, "GitHub sent a redirect that cannot be followed " + what);
        }
        if ("https".equalsIgnoreCase(from.getScheme()) && !"https".equalsIgnoreCase(target.getScheme())) {
            throw new GitHubApiException(0, "GitHub redirected to an unencrypted address " + what);
        }
        return target;
    }

    private static @Nullable URI resolve(URI from, String location) {
        try {
            return from.resolve(location);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * The address a redirect leads to can carry a token, and an exception met there may quote it,
     * so such a failure is described by its type alone.
     */
    private static GitHubApiException failure(String message, boolean redirected, IOException e) {
        return redirected
                ? new GitHubApiException(
                        0,
                        "%s, after a redirect: %s"
                                .formatted(message, e.getClass().getName()))
                : new GitHubApiException(0, message, e);
    }

    private static GitHubApiException timedOut(String what, Duration timeout) {
        return new GitHubApiException(0, "Timed out after %s %s".formatted(seconds(timeout), what));
    }

    private static String seconds(Duration timeout) {
        return timeout.toMillis() / 1000.0 + "s";
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static boolean isHttp(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme());
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && port(a) == port(b);
    }

    private static int port(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    /**
     * Encodes each part of a repository name, branch or commit for the address. A {@code .} or
     * {@code ..} part is refused rather than sent: {@link URI#resolve} would drop it and the parent
     * before it, moving the call to another GitHub API address. The settings refuse such a branch,
     * so this also covers a commit named by GitHub's own answer.
     */
    private static String encodePath(String path) {
        List<String> segments = Arrays.asList(path.split("/", -1));
        if (segments.contains(".") || segments.contains("..")) {
            throw new GitHubApiException(0, "Refusing a GitHub API path with a '.' or '..' part: " + path);
        }
        return segments.stream()
                .map(segment -> URLEncoder.encode(segment, UTF_8).replace("+", "%20"))
                .collect(Collectors.joining("/"));
    }

    private static void closeQuietly(InputStream body) {
        try {
            body.close();
        } catch (IOException e) {
            // the body is being given up, so a failed close changes nothing
        }
    }

    private static ThreadFactory daemonThreads(String name) {
        return task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    /** A response being read. Closing it drops the connection if the body was not read to its end. */
    private record Exchange(
            GuardedBody body, ScheduledFuture<?> expiry, String what, Duration timeout, boolean redirected)
            implements AutoCloseable {

        /** @return why reading the body failed, or null when the connection is not to blame */
        @Nullable GitHubApiException connectionFailure() {
            if (body.expired()) {
                return timedOut(what, timeout);
            }
            IOException broken = body.failure();
            return broken == null ? null : failure("GitHub API call failed " + what, redirected, broken);
        }

        @Override
        public void close() {
            expiry.cancel(false);
            closeQuietly(body);
        }
    }

    /**
     * A response body that can be cut off from another thread: closing the JDK's stream makes a read
     * blocked on a stalled connection fail.
     */
    private static final class GuardedBody extends InputStream {
        private final InputStream body;
        private volatile boolean expired;
        private volatile @Nullable IOException failure;

        GuardedBody(InputStream body) {
            this.body = body;
        }

        void expire() {
            expired = true;
            closeQuietly(body);
        }

        boolean expired() {
            return expired;
        }

        @Nullable IOException failure() {
            return failure;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) == -1 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int read;
            try {
                read = body.read(buffer, offset, length);
            } catch (IOException e) {
                failure = e;
                throw e;
            }
            if (expired) {
                throw new IOException("the deadline passed");
            }
            return read;
        }

        @Override
        public void close() throws IOException {
            body.close();
        }
    }
}
