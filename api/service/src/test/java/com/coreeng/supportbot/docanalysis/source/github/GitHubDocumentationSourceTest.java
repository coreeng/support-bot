package com.coreeng.supportbot.docanalysis.source.github;

import static com.coreeng.supportbot.docanalysis.source.github.TarGz.archive;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import com.coreeng.supportbot.docanalysis.DocumentationPage;
import com.coreeng.supportbot.docanalysis.OpenResult;
import com.coreeng.supportbot.docanalysis.SourceStatus;
import com.coreeng.supportbot.docanalysis.contextmode.ContextMode;
import com.coreeng.supportbot.github.GitHubApiException;
import com.coreeng.supportbot.github.GitHubClient;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.util.unit.DataSize;

class GitHubDocumentationSourceTest {

    private static final String REPOSITORY = "example-org/docs";
    private static final Instant FETCHED_AT = Instant.parse("2026-11-02T09:00:00Z");

    @TempDir
    Path temp;

    private final GitHubClient gitHub = mock(GitHubClient.class);
    private final RecordingMode mode = new RecordingMode("recording", "recording fingerprint");
    private final Logger sourceLogger = (Logger) LoggerFactory.getLogger(GitHubDocumentationSource.class);
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @BeforeEach
    void captureLogs() {
        logged.start();
        sourceLogger.addAppender(logged);
    }

    @AfterEach
    void releaseLogs() {
        sourceLogger.detachAppender(logged);
    }

    @Test
    void readsEveryPageInPathOrderWithTheAreaOfItsTopLevelDirectory() {
        headIs(
                "c1",
                archive()
                        .file("docs/network/ingress.md", "ingress")
                        .file("docs/index.md", "welcome")
                        .file("docs/billing/invoices/overdue.md", "overdue")
                        .file("docs/billing/refunds.md", "refunds")
                        .file("README.md", "not documentation"));

        source().open();

        assertThat(mode.onlyOpening().pages())
                .containsExactly(
                        new DocumentationPage("billing/invoices/overdue.md", "billing", "overdue"),
                        new DocumentationPage("billing/refunds.md", "billing", "refunds"),
                        new DocumentationPage("index.md", null, "welcome"),
                        new DocumentationPage("network/ingress.md", "network", "ingress"));
    }

    @Test
    void handsThePagesWithTheCommitAndTheInputLimitToItsModeAndAnswersWithTheModesResult() {
        headIs("c1", archive().file("docs/a.md", "a"));
        OpenResult modesResult = new OpenResult.Unavailable("the mode's reason");
        mode.answer(modesResult);

        OpenResult result = source(settings(REPOSITORY, "main", "docs", List.of(".md")), 1_234)
                .open();

        assertThat(result).isSameAs(modesResult);
        assertThat(mode.onlyOpening())
                .isEqualTo(new RecordingMode.Opening(List.of(new DocumentationPage("a.md", null, "a")), "c1", 1_234));
    }

    @Test
    void givesNoAreaToPagesThatSitDirectlyInTheConfiguredPath() {
        headIs("c1", archive().file("docs/install.md", "install").file("docs/faq.md", "faq"));

        source().open();

        assertThat(mode.onlyOpening().pages())
                .containsExactly(
                        new DocumentationPage("faq.md", null, "faq"),
                        new DocumentationPage("install.md", null, "install"));
    }

    @Test
    void takesPageIdsRelativeToTheRepositoryRootWhenThePathIsEmpty() {
        headIs("c1", archive().file("guides/start.md", "start").file("index.md", "index"));

        source(settings(REPOSITORY, "main", "", List.of(".md"))).open();

        assertThat(mode.onlyOpening().pages())
                .containsExactly(
                        new DocumentationPage("guides/start.md", "guides", "start"),
                        new DocumentationPage("index.md", null, "index"));
    }

    @Test
    void isUnavailableWithoutGitHubTextWhenNoCopyCanBeObtained() {
        when(gitHub.getBranchHeadCommit(REPOSITORY, "main"))
                .thenThrow(new GitHubApiException(401, "Bad credentials for token ghp_secret"));

        OpenResult result = source().open();

        assertThat(result).isEqualTo(new OpenResult.Unavailable(GitHubDocumentationSource.NO_COPY));
        assertThat(mode.openings()).isEmpty();
    }

    @Test
    void isUnavailableWhenTheCopyHoldsNoPages() {
        headIs("c1", archive().file("README.md", "outside the path").file("docs/diagram.png", "not a page"));

        assertThat(source().open()).isEqualTo(new OpenResult.Unavailable(GitHubDocumentationSource.NO_PAGES));
        assertThat(mode.openings()).isEmpty();
    }

    @Test
    void leavesOutFilesWhosePathCannotIdentifyAPageAndWarnsOnceWithTheirCount() {
        headIs(
                "c1",
                archive()
                        .file("docs/kept.md", "kept")
                        .file("docs/say \"hi\".md", "quote")
                        .file("docs/a<b>.md", "angle brackets")
                        .file("docs/tab\there.md", "control character"));

        source().open();

        assertThat(mode.onlyOpening().pages()).extracting(DocumentationPage::id).containsExactly("kept.md");
        assertThat(logged.list)
                .filteredOn(event -> event.getLevel() == Level.WARN)
                .singleElement()
                .satisfies(event -> assertThat(event.getFormattedMessage()).contains("Left out 3"));
    }

    @Test
    void reportsTheHeldCommitAndFetchTimeWithoutContactingGitHub() {
        GitHubDocumentationSource source = source();
        assertThat(source.status()).isEmpty();
        headIs("c1", archive().file("docs/a.md", "a"));
        source.open();
        clearInvocations(gitHub);

        assertThat(source.status()).contains(new SourceStatus("c1", FETCHED_AT));
        assertThat(source().status()).contains(new SourceStatus("c1", FETCHED_AT));
        verifyNoInteractions(gitHub);
    }

    @Test
    void keepsItsFingerprintAcrossCommitsAndInstances() {
        GitHubDocumentationSource source = source();
        String before = source.fingerprint();
        headIs("c1", archive().file("docs/a.md", "a"));
        source.open();

        assertThat(source.fingerprint()).isEqualTo(before);
        assertThat(source().fingerprint()).isEqualTo(before);
    }

    @Test
    void changesItsFingerprintWithTheRepositoryBranchPathOrFileExtensions() {
        String base =
                source(settings(REPOSITORY, "main", "docs", List.of(".md"))).fingerprint();

        assertThat(List.of(
                        settings("example-org/handbook", "main", "docs", List.of(".md")),
                        settings(REPOSITORY, "release", "docs", List.of(".md")),
                        settings(REPOSITORY, "main", "guides", List.of(".md")),
                        settings(REPOSITORY, "main", "docs", List.of(".md", ".mdx"))))
                .extracting(changed -> source(changed).fingerprint())
                .doesNotContain(base)
                .doesNotHaveDuplicates();
    }

    @Test
    void changesItsFingerprintWithTheModesLabelOrFingerprint() {
        DocumentationAnalysisProps.GitHub settings = settings(REPOSITORY, "main", "docs", List.of(".md"));
        String base = source(settings, new RecordingMode("first", "")).fingerprint();

        assertThat(List.of(new RecordingMode("second", ""), new RecordingMode("first", "prompt v2")))
                .extracting(changed -> source(settings, changed).fingerprint())
                .doesNotContain(base)
                .doesNotHaveDuplicates();
    }

    @Test
    void asksItsModeForItsFingerprintEachTimeAndPassesOnItsFailure() {
        GitHubDocumentationSource source = source();
        String before = source.fingerprint();

        mode.fingerprint("prompt v2");
        String after = source.fingerprint();
        mode.fingerprint(new AnalysisPromptLoadException("no prompt in use"));

        assertThat(after).isNotEqualTo(before);
        assertThatThrownBy(source::fingerprint).isInstanceOf(AnalysisPromptLoadException.class);
    }

    @Test
    void reportsItsModesLabelAsItsMode() {
        assertThat(source().mode()).isEqualTo("recording");
    }

    private GitHubDocumentationSource source() {
        return source(settings(REPOSITORY, "main", "docs", List.of(".md")));
    }

    private GitHubDocumentationSource source(DocumentationAnalysisProps.GitHub settings) {
        return source(settings, 1_000);
    }

    private GitHubDocumentationSource source(DocumentationAnalysisProps.GitHub settings, int maxInputTokens) {
        return source(settings, mode, maxInputTokens);
    }

    private GitHubDocumentationSource source(DocumentationAnalysisProps.GitHub settings, ContextMode contextMode) {
        return source(settings, contextMode, 1_000);
    }

    private GitHubDocumentationSource source(
            DocumentationAnalysisProps.GitHub settings, ContextMode contextMode, int maxInputTokens) {
        DocumentationCopy copy = new DocumentationCopy(gitHub, settings, Clock.fixed(FETCHED_AT, ZoneOffset.UTC));
        return new GitHubDocumentationSource(copy, settings, contextMode, maxInputTokens);
    }

    private DocumentationAnalysisProps.GitHub settings(
            String repository, String branch, String path, List<String> fileExtensions) {
        return new DocumentationAnalysisProps.GitHub(
                repository,
                branch,
                path,
                fileExtensions,
                temp.resolve("documentation-analysis").toString(),
                Duration.ofHours(24),
                DataSize.ofKilobytes(100),
                100);
    }

    private void headIs(String commit, TarGz archive) {
        byte[] bytes = archive.build();
        when(gitHub.getBranchHeadCommit(eq(REPOSITORY), anyString())).thenReturn(commit);
        when(gitHub.downloadArchive(eq(REPOSITORY), eq(commit), any())).thenAnswer(invocation -> {
            try {
                return invocation.<GitHubClient.ArchiveReader<?>>getArgument(2).read(new ByteArrayInputStream(bytes));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private static final class RecordingMode implements ContextMode {

        record Opening(List<DocumentationPage> pages, String version, int maxInputTokens) {}

        private final String label;
        private String fingerprint;
        private @Nullable RuntimeException fingerprintFailure;
        private final List<Opening> openings = new ArrayList<>();
        private OpenResult answer = new OpenResult.Unavailable("no canned answer");

        RecordingMode(String label, String fingerprint) {
            this.label = label;
            this.fingerprint = fingerprint;
        }

        void answer(OpenResult result) {
            this.answer = result;
        }

        void fingerprint(String fingerprint) {
            this.fingerprint = fingerprint;
        }

        void fingerprint(RuntimeException failure) {
            this.fingerprintFailure = failure;
        }

        List<Opening> openings() {
            return List.copyOf(openings);
        }

        Opening onlyOpening() {
            assertThat(openings).hasSize(1);
            return openings.getFirst();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String fingerprint() {
            if (fingerprintFailure != null) {
                throw fingerprintFailure;
            }
            return fingerprint;
        }

        @Override
        public OpenResult open(List<DocumentationPage> pages, String version, int maxInputTokens) {
            openings.add(new Opening(pages, version, maxInputTokens));
            return answer;
        }
    }
}
