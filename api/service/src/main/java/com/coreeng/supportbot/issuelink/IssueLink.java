package com.coreeng.supportbot.issuelink;

import static java.util.Objects.requireNonNull;

import com.google.common.base.Splitter;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * An issue a ticket is linked to, identified by its URL. Any http(s) URL is accepted, so GitHub, Jira and other
 * trackers all work; the label is a short display form of the URL.
 */
public record IssueLink(String url, String label) {
    static final int MAX_URL_LENGTH = 2048;
    static final int MAX_LABEL_LENGTH = 80;

    private static final Pattern GITHUB_ISSUE = Pattern.compile(
            "^https?://(?:www\\.)?github\\.com/([\\w.-]+)/([\\w.-]+)/issues/(\\d+)(?:[/?#].*)?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern JIRA_ISSUE_PATH =
            Pattern.compile("^(.*)/browse/([A-Z][A-Z0-9_]+-\\d+)/?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_PUNCTUATION = Pattern.compile("[,;.]+$");

    /** A host written without a scheme, such as {@code example.com}: dotted, ending in a name of two letters or more. */
    static final Pattern BARE_HOST = Pattern.compile("(?:[A-Za-z0-9_-]+\\.)+[A-Za-z]{2,}(?::\\d+)?");

    /** A host as {@link URI#getHost} won't parse it, such as one with an underscore. */
    private static final Pattern REGISTRY_HOST = Pattern.compile("[A-Za-z0-9._-]+(?::\\d+)?");

    /** Invisible formatting characters, such as text-direction marks, that a raw URL path can carry. */
    private static final Pattern FORMAT_CHARACTERS = Pattern.compile("\\p{Cf}");

    private static final Splitter PARAMETER_SEPARATOR = Splitter.on(Pattern.compile("[?&;]"));

    /** A {@code name=} in text that isn't a parsable URL, found by its separator. */
    private static final Pattern RAW_PARAMETER = Pattern.compile("[?#&;]([^=?#&;]+)=");

    /**
     * Common query or {@code #} parameter names that carry a credential: tokens, secrets, passwords, one-time codes,
     * keys, sessions, OAuth codes and the signatures of pre-signed links. Matched after percent-decoding. A secret
     * under another name, or in the path, isn't caught.
     */
    private static final Pattern CREDENTIAL_PARAMETER = Pattern.compile(
            ".*(token|secret|passw(or)?d|credential|session).*|pwd|pass|passcode|pw|otp|auth|authorization|key"
                    + "|(api|access|private)[_-]?key|.*[_-]key|code|jwt|sid|sig|signature|x-amz-.+|x-goog-.+",
            Pattern.CASE_INSENSITIVE);

    public IssueLink {
        requireNonNull(url, "url must not be null");
        requireNonNull(label, "label must not be null");
    }

    public static IssueLink of(String url) {
        return new IssueLink(url, labelOf(url));
    }

    /** Slack mrkdwn link to the issue, showing the label. */
    public String slackLink() {
        String escapedLabel = label.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        return "<" + url + "|" + escapedLabel + ">";
    }

    /** {@link #normalize(String, boolean)} for text that is a line on its own. */
    public static String normalize(String text) {
        return normalize(text, true);
    }

    /**
     * The trimmed text without trailing {@code , ; .}, with {@code https://} added when it starts with a bare host: one
     * followed by a path, such as {@code example.com/path}, or, when the text is {@code aloneOnLine}, a host on its own
     * such as {@code example.com}. A dotted word among others, such as {@code README.md} in a sentence, is left alone,
     * so it is reported as not a link instead of being saved as one. A valid URL is then put in its {@linkplain
     * #canonical canonical form}, so the different ways of writing one issue's URL count as one issue. Anything else is
     * returned trimmed but unchanged, for {@link #isValid} to judge.
     */
    public static String normalize(String text, boolean aloneOnLine) {
        String trimmed = TRAILING_PUNCTUATION.matcher(text.strip()).replaceFirst("");
        if (trimmed.isEmpty() || trimmed.chars().anyMatch(Character::isWhitespace)) {
            return trimmed;
        }
        String url = trimmed;
        if (!trimmed.contains("://")) {
            int slash = trimmed.indexOf('/');
            String host = slash < 0 ? trimmed : trimmed.substring(0, slash);
            boolean bareHost = BARE_HOST.matcher(host).matches() && (slash >= 0 || aloneOnLine);
            url = bareHost ? "https://" + trimmed : trimmed;
        }
        return isValid(url) ? canonical(url) : url;
    }

    /**
     * One form for every way of writing the same issue's URL:
     *
     * <ul>
     *   <li>a GitHub issue becomes {@code https://github.com/org/repo/issues/123}: lower case, without {@code www.},
     *       and without anything after the number, such as a {@code #issuecomment-…} anchor;
     *   <li>a Jira issue becomes {@code https://host/browse/KEY-123}, keeping any path before {@code /browse} and
     *       dropping anything after the key;
     *   <li>any other URL only gets a lower-case scheme and host and loses a trailing {@code /}. Its query and
     *       {@code #} part are kept, because some trackers need them to find the issue.
     * </ul>
     *
     * Expects a URL that {@link #isValid} accepts.
     */
    static String canonical(String url) {
        Matcher github = GITHUB_ISSUE.matcher(url);
        if (github.matches()) {
            return "https://github.com/" + github.group(1).toLowerCase(Locale.ROOT) + "/"
                    + github.group(2).toLowerCase(Locale.ROOT) + "/issues/" + github.group(3);
        }
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            String authority = uri.getRawAuthority();
            if (scheme == null || authority == null) {
                return url;
            }
            String origin = scheme.toLowerCase(Locale.ROOT) + "://" + authority.toLowerCase(Locale.ROOT);
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            Matcher jira = JIRA_ISSUE_PATH.matcher(path);
            if (jira.matches()) {
                return origin + jira.group(1) + "/browse/" + jira.group(2).toUpperCase(Locale.ROOT);
            }
            while (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
            String fragment = uri.getRawFragment() == null ? "" : "#" + uri.getRawFragment();
            return origin + path + query + fragment;
        } catch (URISyntaxException e) {
            return url;
        }
    }

    /**
     * Whether the text is an absolute http(s) URL with a host, short enough to store, and without {@linkplain
     * #carriesCredentials credentials}, so credentials are never saved or shown on a card.
     */
    public static boolean isValid(String url) {
        if (url.isBlank() || url.length() > MAX_URL_LENGTH || url.chars().anyMatch(Character::isWhitespace)) {
            return false;
        }
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            return scheme != null
                    && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                    && hostOf(uri) != null
                    && !carriesCredentials(uri);
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /**
     * Whether the text carries a credential: a user name or password ({@code https://user:pass@host}), or a query or
     * {@code #} parameter such as {@code ?token=}, {@code ?api_key=} or a pre-signed link's {@code X-Amz-Signature}.
     * Text that doesn't parse as a URL is checked as written, so a malformed link is still never repeated back.
     */
    public static boolean carriesCredentials(String text) {
        try {
            return carriesCredentials(new URI(text));
        } catch (URISyntaxException e) {
            int scheme = text.indexOf("://");
            int pathStart = scheme < 0 ? -1 : text.indexOf('/', scheme + 3);
            String authority = scheme < 0 ? "" : text.substring(scheme + 3, pathStart < 0 ? text.length() : pathStart);
            if (authority.contains("@")) {
                return true;
            }
            Matcher parameter = RAW_PARAMETER.matcher(text);
            while (parameter.find()) {
                if (isCredentialName(parameter.group(1))) {
                    return true;
                }
            }
            return false;
        }
    }

    private static boolean carriesCredentials(URI uri) {
        return uri.getRawUserInfo() != null
                || hasCredentialParameter(uri.getRawQuery())
                || hasCredentialParameter(uri.getRawFragment());
    }

    /** Whether any {@code name=value} pair in the query or {@code #} part has a credential's name. */
    private static boolean hasCredentialParameter(@Nullable String part) {
        if (part == null) {
            return false;
        }
        for (String pair : PARAMETER_SEPARATOR.split(part)) {
            int equals = pair.indexOf('=');
            if (equals > 0 && isCredentialName(pair.substring(0, equals))) {
                return true;
            }
        }
        return false;
    }

    /** Whether the parameter name, percent-decoded, is a credential's. */
    private static boolean isCredentialName(String rawName) {
        String name;
        try {
            name = URLDecoder.decode(rawName, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            name = rawName;
        }
        return CREDENTIAL_PARAMETER.matcher(name.strip()).matches();
    }

    /** The URL's host, including one with an underscore that {@link URI#getHost} won't parse; null when it has none. */
    private static @Nullable String hostOf(URI uri) {
        if (uri.getHost() != null) {
            return uri.getHost();
        }
        String authority = uri.getRawAuthority();
        if (authority == null
                || uri.getRawUserInfo() != null
                || !REGISTRY_HOST.matcher(authority).matches()) {
            return null;
        }
        int port = authority.indexOf(':');
        return port < 0 ? authority : authority.substring(0, port);
    }

    /**
     * {@code org/repo#123} for a GitHub issue, {@code KEY-123} for a Jira issue (its path ending in {@code /browse/KEY-123}),
     * otherwise host and path, shortened to {@value #MAX_LABEL_LENGTH} characters. Only the path is read, as written,
     * so a query can't make a link to one host look like another's issue, and no decoded character such as a newline
     * or a text-direction mark reaches the label.
     */
    static String labelOf(String url) {
        Matcher github = GITHUB_ISSUE.matcher(url);
        if (github.matches()) {
            return github.group(1) + "/" + github.group(2) + "#" + github.group(3);
        }
        try {
            URI uri = new URI(url);
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            Matcher jira = JIRA_ISSUE_PATH.matcher(path);
            if (jira.matches()) {
                return jira.group(2).toUpperCase(Locale.ROOT);
            }
            String host = hostOf(uri);
            if (host == null) {
                return url;
            }
            String label = FORMAT_CHARACTERS
                    .matcher(host.toLowerCase(Locale.ROOT) + path)
                    .replaceAll("");
            label = label.endsWith("/") ? label.substring(0, label.length() - 1) : label;
            return label.length() > MAX_LABEL_LENGTH ? label.substring(0, MAX_LABEL_LENGTH - 1) + "…" : label;
        } catch (URISyntaxException e) {
            return url;
        }
    }
}
