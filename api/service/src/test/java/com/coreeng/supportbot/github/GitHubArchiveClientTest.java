package com.coreeng.supportbot.github;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.coreeng.supportbot.github.GitHubArchiveClient.Timeouts;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.kohsuke.github.authorization.AuthorizationProvider;

class GitHubArchiveClientTest {

    private static final String REPOSITORY = "example-org/docs";
    private static final String CREDENTIAL = "token api-credential";
    private static final String DOWNLOAD_TOKEN = "s3cr3t-download-token";
    private static final String DOWNLOAD_PATH = "/example-org/docs/legacy.tar.gz/c1";
    private static final Timeouts PATIENT =
            new Timeouts(Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofSeconds(30));
    private static final Timeouts IMPATIENT =
            new Timeouts(Duration.ofSeconds(10), Duration.ofSeconds(1), Duration.ofSeconds(1));
    private static final Duration WELL_WITHIN_A_TEST = Duration.ofSeconds(15);

    private final ExecutorService handlers = Executors.newCachedThreadPool();
    private final CountDownLatch testEnded = new CountDownLatch(1);
    private final List<GitHubArchiveClient> clients = new ArrayList<>();
    private final Stub api = new Stub();
    private final Stub downloads = new Stub();

    @AfterEach
    void stop() {
        testEnded.countDown();
        clients.forEach(GitHubArchiveClient::close);
        api.stop();
        downloads.stop();
        handlers.shutdownNow();
    }

    @Test
    void resolvesABranchToItsHeadCommitWithTheCredentials() {
        api.respond(exchange -> send(exchange, 200, "{\"name\":\"main\",\"commit\":{\"sha\":\"abc123\"}}"));

        assertThat(client(PATIENT).getBranchHeadCommit(REPOSITORY, "main")).isEqualTo("abc123");
        assertThat(api.requests).containsExactly(new Request("/repos/example-org/docs/branches/main", CREDENTIAL));
    }

    @Test
    void resolvesABranchUnderTheApiPathOfAGitHubEnterpriseServer() {
        api.respond(exchange -> send(exchange, 200, "{\"commit\":{\"sha\":\"abc123\"}}"));
        GitHubArchiveClient enterprise = client(api.url() + "/api/v3", () -> CREDENTIAL, PATIENT);

        assertThat(enterprise.getBranchHeadCommit(REPOSITORY, "release/1.0 beta"))
                .isEqualTo("abc123");
        assertThat(api.requests)
                .containsExactly(new Request("/api/v3/repos/example-org/docs/branches/release/1.0%20beta", CREDENTIAL));
    }

    @ParameterizedTest
    @ValueSource(strings = {"..", ".", "../../x", "release/../main", "main/."})
    void refusesABranchWithADotPartWithoutCallingGitHub(String branch) {
        api.respond(exchange -> send(exchange, 200, "{\"commit\":{\"sha\":\"abc123\"}}"));
        GitHubArchiveClient enterprise = client(api.url() + "/api/v3", () -> CREDENTIAL, PATIENT);

        assertThatThrownBy(() -> enterprise.getBranchHeadCommit(REPOSITORY, branch))
                .isInstanceOf(GitHubApiException.class)
                .hasMessageContaining("'.' or '..' part");
        assertThat(api.requests).isEmpty();
    }

    @Test
    void refusesToDownloadACommitWithADotPartWithoutCallingGitHub() {
        api.respond(exchange -> send(exchange, 200, "archive"));

        assertThatThrownBy(() -> client(PATIENT).downloadArchive(REPOSITORY, "../../x", archive -> 0))
                .isInstanceOf(GitHubApiException.class)
                .hasMessageContaining("'.' or '..' part");
        assertThat(api.requests).isEmpty();
    }

    @Test
    void reportsAMissingRepositoryOrBranchAs404() {
        api.respond(exchange -> send(exchange, 404, "{\"message\":\"Not Found\"}"));

        assertThatThrownBy(() -> client(PATIENT).getBranchHeadCommit(REPOSITORY, "gone"))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> assertThat(e.statusCode())
                        .isEqualTo(404))
                .hasMessage("Repository or branch not found: example-org/docs@gone");
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 429, 500, 503})
    void failsABranchLookupAtOnceWithTheStatusGitHubAnswered(int status) {
        api.respond(exchange -> {
            exchange.getResponseHeaders().add("Retry-After", "3600");
            exchange.getResponseHeaders().add("X-RateLimit-Remaining", "0");
            send(exchange, status, "{\"message\":\"no\"}");
        });

        assertThatThrownBy(() -> client(PATIENT).getBranchHeadCommit(REPOSITORY, "main"))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> assertThat(e.statusCode())
                        .isEqualTo(status))
                .hasMessageContaining("example-org/docs@main");
        assertThat(api.requests).hasSize(1);
    }

    @Test
    void failsABranchLookupWhoseAnswerNamesNoCommit() {
        api.respond(exchange -> send(exchange, 200, "{\"name\":\"main\"}"));

        assertThatThrownBy(() -> client(PATIENT).getBranchHeadCommit(REPOSITORY, "main"))
                .isInstanceOf(GitHubApiException.class)
                .hasMessageContaining("example-org/docs@main");
    }

    @Test
    void failsABranchLookupWhoseAnswerIsNotJson() {
        api.respond(exchange -> send(exchange, 200, "<html>maintenance</html>"));

        assertThatThrownBy(() -> client(PATIENT).getBranchHeadCommit(REPOSITORY, "main"))
                .isInstanceOf(GitHubApiException.class)
                .hasMessageContaining("example-org/docs@main");
    }

    @Test
    void givesUpOnABranchLookupThatIsNeverAnswered() {
        api.respond(exchange -> awaitTheEndOfTheTest());

        assertThatThrownBy(() -> client(IMPATIENT).getBranchHeadCommit(REPOSITORY, "main"))
                .isInstanceOf(GitHubApiException.class)
                .hasMessageContaining("example-org/docs@main");
    }

    @Test
    void givesUpOnABranchLookupWhoseAnswerStalls() {
        api.respond(exchange -> {
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write("{\"commit\":".getBytes(UTF_8));
            exchange.getResponseBody().flush();
            awaitTheEndOfTheTest();
        });

        assertThatThrownBy(() -> client(IMPATIENT).getBranchHeadCommit(REPOSITORY, "main"))
                .isInstanceOf(GitHubApiException.class)
                .hasMessageContaining("Timed out")
                .hasMessageContaining("example-org/docs@main");
    }

    @Test
    void failsABranchLookupWhenGitHubCannotBeReached() {
        api.stop();

        assertThatThrownBy(() -> client(PATIENT).getBranchHeadCommit(REPOSITORY, "main"))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> assertThat(e.statusCode())
                        .isZero())
                .hasMessageContaining("example-org/docs@main");
    }

    @Test
    void givesUpWhenTheCredentialsDoNotArrive() {
        AuthorizationProvider stuck = () -> {
            awaitTheEndOfTheTest();
            return CREDENTIAL;
        };

        assertThatThrownBy(() -> client(api.url(), stuck, IMPATIENT).getBranchHeadCommit(REPOSITORY, "main"))
                .isInstanceOf(GitHubApiException.class)
                .hasMessageContaining("Timed out");
        assertThat(api.requests).isEmpty();
    }

    @Test
    void failsWhenTheCredentialsCannotBeHad() {
        AuthorizationProvider failing = () -> {
            throw new IOException("installation suspended");
        };

        assertThatThrownBy(() -> client(api.url(), failing, PATIENT).getBranchHeadCommit(REPOSITORY, "main"))
                .isInstanceOf(GitHubApiException.class)
                .hasRootCauseMessage("installation suspended");
    }

    @Test
    void keepsTheCredentialsOnARedirectWithinGitHub() {
        api.respond(exchange -> {
            if (exchange.getRequestURI().getPath().startsWith("/repositories/")) {
                send(exchange, 200, "{\"commit\":{\"sha\":\"abc123\"}}");
            } else {
                redirect(exchange, 301, "/repositories/42/branches/main");
            }
        });

        assertThat(client(PATIENT).getBranchHeadCommit(REPOSITORY, "main")).isEqualTo("abc123");
        assertThat(api.requests)
                .containsExactly(
                        new Request("/repos/example-org/docs/branches/main", CREDENTIAL),
                        new Request("/repositories/42/branches/main", CREDENTIAL));
    }

    @Test
    void followsTheArchiveRedirectWithoutSendingTheCredentialsToTheOtherHost() {
        api.respond(exchange -> redirect(exchange, 302, downloadUrl()));
        downloads.respond(exchange -> send(exchange, 200, "archive"));

        String read =
                client(PATIENT).downloadArchive(REPOSITORY, "c1", archive -> new String(archive.readAllBytes(), UTF_8));

        assertThat(read).isEqualTo("archive");
        assertThat(api.requests).containsExactly(new Request("/repos/example-org/docs/tarball/c1", CREDENTIAL));
        assertThat(downloads.requests).containsExactly(new Request(DOWNLOAD_PATH + "?token=" + DOWNLOAD_TOKEN, null));
    }

    @Test
    void handsTheArchiveOverWhileItIsStillArriving() {
        CountDownLatch readerSawTheStart = new CountDownLatch(1);
        AtomicBoolean startWasReadBeforeTheEndWasSent = new AtomicBoolean();
        api.respond(exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write("start".getBytes(UTF_8));
                body.flush();
                startWasReadBeforeTheEndWasSent.set(await(readerSawTheStart));
                body.write(" end".getBytes(UTF_8));
            }
        });

        String read = client(PATIENT).downloadArchive(REPOSITORY, "c1", archive -> {
            String start = new String(archive.readNBytes(5), UTF_8);
            readerSawTheStart.countDown();
            return start + new String(archive.readAllBytes(), UTF_8);
        });

        assertThat(read).isEqualTo("start end");
        assertThat(startWasReadBeforeTheEndWasSent).isTrue();
    }

    @Test
    void reportsAMissingRepositoryOrCommitAs404() {
        api.respond(exchange -> send(exchange, 404, "{\"message\":\"Not Found\"}"));

        assertThatThrownBy(() -> client(PATIENT).downloadArchive(REPOSITORY, "c1", archive -> "unread"))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> assertThat(e.statusCode())
                        .isEqualTo(404))
                .hasMessage("Repository or commit not found: example-org/docs@c1");
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 429, 500, 502})
    void failsADownloadAtOnceWithTheStatusGitHubAnswered(int status) {
        api.respond(exchange -> {
            exchange.getResponseHeaders().add("Retry-After", "3600");
            send(exchange, status, "{\"message\":\"no\"}");
        });

        assertThatThrownBy(() -> client(PATIENT).downloadArchive(REPOSITORY, "c1", archive -> "unread"))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> assertThat(e.statusCode())
                        .isEqualTo(status))
                .hasMessageContaining("example-org/docs@c1");
        assertThat(api.requests).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 404, 429, 503})
    void failsADownloadTheOtherHostRefusesWithoutNamingItsAddress(int status) {
        api.respond(exchange -> redirect(exchange, 302, downloadUrl()));
        downloads.respond(exchange -> send(exchange, status, "no"));

        assertThatThrownBy(() -> client(PATIENT).downloadArchive(REPOSITORY, "c1", archive -> "unread"))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> {
                    assertThat(e.statusCode()).isEqualTo(status);
                    assertTheDownloadAddressIsNotIn(e);
                });
        assertThat(downloads.requests).hasSize(1);
    }

    @Test
    void givesUpOnADownloadThatStallsWithoutNamingItsAddress() {
        api.respond(exchange -> redirect(exchange, 302, downloadUrl()));
        downloads.respond(exchange -> {
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write("start".getBytes(UTF_8));
            exchange.getResponseBody().flush();
            awaitTheEndOfTheTest();
        });
        long started = System.nanoTime();

        assertThatThrownBy(() -> client(IMPATIENT).downloadArchive(REPOSITORY, "c1", archive -> archive.readAllBytes()))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> {
                    assertThat(e).hasMessageContaining("Timed out").hasMessageContaining("example-org/docs@c1");
                    assertTheDownloadAddressIsNotIn(e);
                });
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(WELL_WITHIN_A_TEST);
    }

    @Test
    void givesUpOnADownloadWhoseReaderOutlastsTheDeadline() {
        api.respond(exchange -> send(exchange, 200, "archive"));

        assertThatThrownBy(() -> client(IMPATIENT).downloadArchive(REPOSITORY, "c1", archive -> {
                    pause(IMPATIENT.archiveDownload().plusMillis(500));
                    return archive.readAllBytes();
                }))
                .isInstanceOf(GitHubApiException.class)
                .hasMessageContaining("Timed out");
    }

    @Test
    void reportsADownloadCutShortAsGitHubsFailureWithoutNamingItsAddress() {
        api.respond(exchange -> redirect(exchange, 302, downloadUrl()));
        downloads.respond(exchange -> {
            exchange.sendResponseHeaders(200, 1_000);
            exchange.getResponseBody().write("start".getBytes(UTF_8));
            exchange.getResponseBody().flush();
            exchange.close();
        });

        assertThatThrownBy(() -> client(PATIENT).downloadArchive(REPOSITORY, "c1", archive -> archive.readAllBytes()))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> {
                    assertThat(e).hasMessageContaining("example-org/docs@c1");
                    assertTheDownloadAddressIsNotIn(e);
                });
    }

    @Test
    void failsWithoutNamingTheAddressWhenTheOtherHostCannotBeReached() {
        api.respond(exchange -> redirect(exchange, 302, downloadUrl()));
        downloads.stop();

        assertThatThrownBy(() -> client(PATIENT).downloadArchive(REPOSITORY, "c1", archive -> "unread"))
                .isInstanceOfSatisfying(GitHubApiException.class, e -> {
                    assertThat(e).hasMessageContaining("example-org/docs@c1");
                    assertTheDownloadAddressIsNotIn(e);
                });
    }

    @Test
    void failsWithoutNamingTheAddressWhenTheRedirectCannotBeFollowed() {
        api.respond(exchange ->
                redirect(exchange, 302, "ftp://downloads.example.com" + DOWNLOAD_PATH + "?token=" + DOWNLOAD_TOKEN));

        assertThatThrownBy(() -> client(PATIENT).downloadArchive(REPOSITORY, "c1", archive -> "unread"))
                .isInstanceOfSatisfying(
                        GitHubApiException.class, GitHubArchiveClientTest::assertTheDownloadAddressIsNotIn);
    }

    @Test
    void failsWithoutNamingTheAddressWhenTheRedirectIsNotAnAddress() {
        api.respond(exchange ->
                redirect(exchange, 302, "http://[not an address" + DOWNLOAD_PATH + "?token=" + DOWNLOAD_TOKEN));

        assertThatThrownBy(() -> client(PATIENT).downloadArchive(REPOSITORY, "c1", archive -> "unread"))
                .isInstanceOfSatisfying(
                        GitHubApiException.class, GitHubArchiveClientTest::assertTheDownloadAddressIsNotIn);
    }

    @Test
    void stopsFollowingRedirectsThatNeverEnd() {
        api.respond(exchange -> redirect(exchange, 302, exchange.getRequestURI().getPath()));

        assertThatThrownBy(() -> client(PATIENT).downloadArchive(REPOSITORY, "c1", archive -> "unread"))
                .isInstanceOf(GitHubApiException.class)
                .hasMessageContaining("redirected too many times");
        assertThat(api.requests).hasSize(6);
    }

    @Test
    void passesOnTheReadersOwnFailureRatherThanReportingItAsGitHubs() {
        api.respond(exchange -> send(exchange, 200, "archive"));

        assertThatThrownBy(() -> client(PATIENT).downloadArchive(REPOSITORY, "c1", archive -> {
                    throw new IOException("disk full");
                }))
                .isInstanceOf(UncheckedIOException.class)
                .hasRootCauseMessage("disk full");
    }

    private GitHubArchiveClient client(Timeouts timeouts) {
        return client(api.url(), () -> CREDENTIAL, timeouts);
    }

    private GitHubArchiveClient client(String apiBaseUrl, AuthorizationProvider authorization, Timeouts timeouts) {
        GitHubArchiveClient client = new GitHubArchiveClient(apiBaseUrl, authorization, timeouts);
        clients.add(client);
        return client;
    }

    private String downloadUrl() {
        return downloads.url() + DOWNLOAD_PATH + "?token=" + DOWNLOAD_TOKEN;
    }

    private static void assertTheDownloadAddressIsNotIn(Throwable thrown) {
        StringWriter said = new StringWriter();
        thrown.printStackTrace(new PrintWriter(said));
        assertThat(said.toString()).doesNotContain(DOWNLOAD_TOKEN).doesNotContain("legacy.tar.gz");
    }

    private void awaitTheEndOfTheTest() {
        await(testEnded);
    }

    private static void pause(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(WELL_WITHIN_A_TEST.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void redirect(HttpExchange exchange, int status, String location) throws IOException {
        exchange.getResponseHeaders().add("Location", location);
        exchange.sendResponseHeaders(status, -1);
        exchange.close();
    }

    private record Request(String pathAndQuery, @Nullable String authorization) {}

    @FunctionalInterface
    private interface Responder {
        void respond(HttpExchange exchange) throws IOException;
    }

    private final class Stub {
        private final HttpServer server;
        private final List<Request> requests = new CopyOnWriteArrayList<>();
        private volatile Responder responder = exchange -> send(exchange, 500, "no answer set");
        private boolean stopped;

        Stub() {
            try {
                server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            server.setExecutor(handlers);
            server.createContext("/", exchange -> {
                requests.add(new Request(
                        exchange.getRequestURI().toString(),
                        exchange.getRequestHeaders().getFirst("Authorization")));
                responder.respond(exchange);
            });
            server.start();
        }

        void respond(Responder responder) {
            this.responder = responder;
        }

        void stop() {
            if (!stopped) {
                stopped = true;
                server.stop(0);
            }
        }

        String url() {
            InetSocketAddress address = server.getAddress();
            try {
                return new URI("http", null, address.getAddress().getHostAddress(), address.getPort(), null, null, null)
                        .toString();
            } catch (URISyntaxException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
