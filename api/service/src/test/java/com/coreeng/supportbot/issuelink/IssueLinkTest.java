package com.coreeng.supportbot.issuelink;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class IssueLinkTest {

    @ParameterizedTest
    @CsvSource({
        "https://github.com/org/repo/issues/123, org/repo#123",
        "https://github.com/org/repo.name/issues/7#issuecomment-1, org/repo.name#7",
        "https://example.atlassian.net/browse/KEY-45, KEY-45",
        "https://jira.example.com/jira/browse/AB_C-9?focusedId=1, AB_C-9",
        "https://github.com/org/repo/pull/12, github.com/org/repo/pull/12",
        "https://Example.com/docs/page/, example.com/docs/page",
        // Only the path is read, as written: a query can't pass for another tracker's key, nor decode into the label.
        "https://example.com/redirect?to=/browse/ABC-1, example.com/redirect",
        "https://example.com/a%0Ab%7Cc, example.com/a%0Ab%7Cc",
        "https://my_host.example.com/browse/KEY-1, KEY-1",
        "https://my_host.example.com/docs, my_host.example.com/docs",
    })
    void labels(String url, String expected) {
        assertThat(IssueLink.of(url).label()).isEqualTo(expected);
    }

    @org.junit.jupiter.api.Test
    void labelsDropInvisibleFormattingCharacters() {
        assertThat(IssueLink.of("https://example.com/a\u202Eb").label()).isEqualTo("example.com/ab");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://github.com/org/repo/issues/1",
                "http://example.com/browse/KEY-1",
                "HTTPS://example.com/x",
                "https://my_host.example.com/browse/KEY-1"
            })
    void acceptsHttpUrls(String url) {
        assertThat(IssueLink.isValid(url)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "not a url",
                "github.com/org/repo/issues/1",
                "ftp://example.com/x",
                "javascript:alert(1)",
                "https://",
                "https://example.com/a b",
                "<https://example.com/x|x>",
                "https://user:secret@example.com/browse/KEY-1",
                "https://token@github.com/org/repo/issues/1",
                "user:secret@example.com/x"
            })
    void rejectsAnythingElse(String url) {
        assertThat(IssueLink.isValid(url)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://user:secret@example.com/browse/KEY-1",
                "https://example.com/issues/7?token=abc",
                "https://example.com/issues/7?a=1&access_token=abc",
                "https://example.com/issues/7?api_key=abc",
                "https://example.com/issues/7?apiKey=abc",
                "https://example.com/issues/7?client_secret=abc",
                "https://example.com/issues/7?password=abc",
                "https://example.com/issues/7?sig=abc",
                "https://bucket.example.com/f?X-Amz-Signature=abc&X-Amz-Credential=def",
                "https://example.com/#/issue/7?auth=abc",
                "https://example.com/callback#access_token=abc",
                "https://example.com/issues/7?key=abc",
                "https://example.com/issues/7?accessKey=abc",
                "https://example.com/issues/7?private_key=abc",
                "https://example.com/issues/7?%74oken=abc",
                "https://example.com/issues/7?code=abc",
                "https://example.com/issues/7?jwt=abc",
                "https://example.com/issues/7?session_id=abc",
                "https://example.com/issues/7?pass=abc",
                "https://example.com/issues/7?pw=abc",
                "https://example.com/issues/7?otp=123456",
            })
    void refusesLinksCarryingACredential(String url) {
        assertThat(IssueLink.carriesCredentials(url)).isTrue();
        assertThat(IssueLink.isValid(url)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://example.com/issues/7",
                "https://example.com/show?id=7&view=full",
                "https://example.com/#/issue/7",
                "https://example.com/issues/7?q=token",
                "https://example.com/issues/7?monkey=1",
                "https://example.com/issues/7?passenger=1",
                "not a url",
                "user@example.com",
            })
    void acceptsLinksWithoutACredential(String url) {
        assertThat(IssueLink.carriesCredentials(url)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://example.com/a{b}?access_token=abc",
                "https://user:pa{ss@example.com/x",
                "https://example.com/a b#token=abc",
            })
    void findsACredentialInTextThatDoesNotParseAsAUrl(String text) {
        assertThat(IssueLink.isValid(text)).isFalse();
        assertThat(IssueLink.carriesCredentials(text)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        // A host without a path only counts as one when it's alone on its line.
        "README.md, false, README.md",
        "README.md, true, https://readme.md",
        "example.com/x, false, https://example.com/x",
        "example.org, false, example.org",
        "example.org, true, https://example.org",
        "'i.e.', true, i.e",
        "file.txt:3, false, file.txt:3",
    })
    void addsHttpsOnlyToWhatLooksLikeAHost(String word, boolean aloneOnLine, String expected) {
        assertThat(IssueLink.normalize(word, aloneOnLine)).isEqualTo(expected);
    }

    @org.junit.jupiter.api.Test
    void rejectsOverlongUrls() {
        assertThat(IssueLink.isValid("https://example.com/" + "a".repeat(IssueLink.MAX_URL_LENGTH)))
                .isFalse();
    }

    @org.junit.jupiter.api.Test
    void shortensLongFallbackLabels() {
        String label = IssueLink.of("https://example.com/" + "x".repeat(200)).label();

        assertThat(label)
                .hasSize(IssueLink.MAX_LABEL_LENGTH)
                .startsWith("example.com/xxx")
                .endsWith("…");
    }

    @org.junit.jupiter.api.Test
    void slackLinkEscapesTheLabel() {
        assertThat(new IssueLink("https://example.com/x", "a&b<c>").slackLink())
                .isEqualTo("<https://example.com/x|a&amp;b&lt;c&gt;>");
    }

    @ParameterizedTest
    @CsvSource({
        "example.org, https://example.org",
        "github.com/org/repo/issues/2, https://github.com/org/repo/issues/2",
        "'  https://example.com/x  ', https://example.com/x",
        "http://example.com/x, http://example.com/x",
        "org/repo#12, org/repo#12",
        "KEY-123, KEY-123",
        "see example.org, see example.org",
        "'https://example.com/x,', https://example.com/x",
        "'example.com/x.', https://example.com/x",
        "'https://example.com;', https://example.com",
    })
    void normalizesBareHosts(String text, String expected) {
        assertThat(IssueLink.normalize(text)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
        // One GitHub issue, however it was copied.
        "https://github.com/example-org/platform/issues/123, https://github.com/example-org/platform/issues/123",
        "https://github.com/example-org/platform/issues/123#issuecomment-987,"
                + " https://github.com/example-org/platform/issues/123",
        "https://github.com/example-org/platform/issues/123/, https://github.com/example-org/platform/issues/123",
        "https://github.com/example-org/platform/issues/123?q=1, https://github.com/example-org/platform/issues/123",
        "http://www.github.com/Example-Org/Platform/issues/123, https://github.com/example-org/platform/issues/123",
        "github.com/example-org/platform/issues/123, https://github.com/example-org/platform/issues/123",
        // One Jira issue, keeping any path before /browse.
        "https://tracker.example.com/browse/KEY-45, https://tracker.example.com/browse/KEY-45",
        "https://Tracker.Example.com/browse/KEY-45/, https://tracker.example.com/browse/KEY-45",
        "https://tracker.example.com/browse/key-45?focusedCommentId=9#comment-9,"
                + " https://tracker.example.com/browse/KEY-45",
        "https://example.com/jira/browse/KEY-45, https://example.com/jira/browse/KEY-45",
        // Other trackers: only the scheme, host and trailing slash change.
        "HTTPS://Example.COM/Issues/7/, https://example.com/Issues/7",
        "https://example.com/, https://example.com",
        "http://example.com/x, http://example.com/x",
        "https://example.com:8443/x/, https://example.com:8443/x",
        "https://example.com/show?id=7, https://example.com/show?id=7",
        "https://example.com/#/issue/7, https://example.com#/issue/7",
        "https://github.com/example-org/platform/pull/5/, https://github.com/example-org/platform/pull/5",
    })
    void normalizesEveryFormOfOneIssueToTheSameUrl(String text, String expected) {
        assertThat(IssueLink.normalize(text)).isEqualTo(expected);
    }

    @org.junit.jupiter.api.Test
    void labelsTheCanonicalForm() {
        assertThat(IssueLink.of(IssueLink.normalize("http://www.github.com/Example-Org/Platform/issues/123#x"))
                        .label())
                .isEqualTo("example-org/platform#123");
    }
}
