package com.coreeng.supportbot.docanalysis.source.github;

import static com.coreeng.supportbot.docanalysis.source.github.TarGz.archive;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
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
import com.coreeng.supportbot.analysis.AnalysisPromptType;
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
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.util.FileSystemUtils;
import org.springframework.util.unit.DataSize;

class GitHubDocumentationSourceTest {

    private static final String REPOSITORY = "example-org/docs";
    private static final Instant FETCHED_AT = Instant.parse("2026-11-02T09:00:00Z");

    @TempDir
    Path temp;

    private final GitHubClient gitHub = mock(GitHubClient.class);
    private final SignallingClock clock = new SignallingClock(FETCHED_AT);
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
    void isUnavailableNamingTheFileNamesWhenEveryFileIsLeftOut() {
        headIs("c1", archive().file("docs/say \"hi\".md", "quote").file("docs/ /setup.md", "blank directory"));

        OpenResult result = source().open();

        assertThat(result).isEqualTo(new OpenResult.Unavailable(GitHubDocumentationSource.EVERY_FILE_LEFT_OUT));
        assertThat(mode.openings()).isEmpty();
    }

    @Test
    void isUnavailableWithNoCopyHeldWhenTheCopyHeldIsGoneAndCannotBeFetchedAgain() throws IOException {
        headIs("c1", archive().file("docs/a.md", "a"));
        GitHubDocumentationSource source = source();
        source.open();
        FileSystemUtils.deleteRecursively(heldDirectory());
        when(gitHub.getBranchHeadCommit(eq(REPOSITORY), anyString()))
                .thenThrow(new GitHubApiException(503, "unavailable"));

        OpenResult result = source.open();

        assertThat(result).isEqualTo(new OpenResult.Unavailable(GitHubDocumentationSource.NO_COPY));
        assertThat(source.status()).isEmpty();
        assertThat(mode.openings()).hasSize(1);
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void isUnavailableWhenAPageOfTheCopyCannotBeRead() throws IOException {
        headIs("c1", archive().file("docs/a.md", "a"));
        GitHubDocumentationSource source = source();
        source.open();
        Path page = heldDirectory().resolve("a.md");
        Set<PosixFilePermission> readable = Files.getPosixFilePermissions(page);
        Files.setPosixFilePermissions(page, Set.of());
        try {
            assumeFalse(Files.isReadable(page), "the file stays readable, as it does for root");

            OpenResult result = source.open();

            assertThat(result).isEqualTo(new OpenResult.Unavailable(GitHubDocumentationSource.UNREADABLE_COPY));
            assertThat(mode.openings()).hasSize(1);
        } finally {
            Files.setPosixFilePermissions(page, readable);
        }
    }

    @Test
    void readsTheExpiredCopyHeldWhenItCannotBeRefreshed() {
        headIs("c1", archive().file("docs/a.md", "a"));
        GitHubDocumentationSource source = source();
        source.open();
        clock.advance(Duration.ofHours(30));
        when(gitHub.getBranchHeadCommit(eq(REPOSITORY), anyString()))
                .thenThrow(new GitHubApiException(503, "unavailable"));

        source.open();

        RecordingMode.Opening fromTheHeldCopy =
                new RecordingMode.Opening(List.of(new DocumentationPage("a.md", null, "a")), "c1", 1_000);
        assertThat(mode.openings()).containsExactly(fromTheHeldCopy, fromTheHeldCopy);
        assertThat(source.status()).contains(new SourceStatus("c1", FETCHED_AT));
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
    void leavesOutAFileWhoseDirectoryDirectlyUnderThePathHasABlankName() {
        headIs(
                "c1",
                archive()
                        .file("docs/kept.md", "kept")
                        .file("docs/ /setup.md", "blank directory")
                        .file("docs/guides/ /nested.md", "blank further down"));

        source().open();

        assertThat(mode.onlyOpening().pages())
                .containsExactly(
                        new DocumentationPage("guides/ /nested.md", "guides", "blank further down"),
                        new DocumentationPage("kept.md", null, "kept"));
        assertThat(logged.list)
                .filteredOn(event -> event.getLevel() == Level.WARN)
                .singleElement()
                .satisfies(event -> assertThat(event.getFormattedMessage()).contains("Left out 1"));
    }

    @Test
    void readsAFileThatIsNotValidUtf8WithTheBrokenBytesReplaced() {
        headIs("c1", archive().file("docs/broken.md", new byte[] {'a', (byte) 0xC3, (byte) 0x28, 'b'}));

        source().open();

        assertThat(mode.onlyOpening().pages()).containsExactly(new DocumentationPage("broken.md", null, "a\uFFFD(b"));
    }

    @Test
    void doesNotReadThroughASymbolicLinkInTheCopy() throws IOException {
        headIs("c1", archive().file("docs/a.md", "a"));
        GitHubDocumentationSource source = source();
        source.open();
        Path outside = Files.writeString(temp.resolve("outside.md"), "not documentation");
        Files.createSymbolicLink(heldDirectory().resolve("link.md"), outside);

        source.open();

        assertThat(mode.openings().getLast().pages())
                .extracting(DocumentationPage::id)
                .containsExactly("a.md");
    }

    @Test
    void readsTheNewerCommitOnceTheCopyHasExpiredAndTheBranchHasMoved() {
        headIs("c1", archive().file("docs/old.md", "old"));
        GitHubDocumentationSource source = source();
        source.open();
        clock.advance(Duration.ofHours(30));
        headIs("c2", archive().file("docs/new.md", "new"));

        source.open();

        assertThat(mode.openings())
                .containsExactly(
                        new RecordingMode.Opening(List.of(new DocumentationPage("old.md", null, "old")), "c1", 1_000),
                        new RecordingMode.Opening(List.of(new DocumentationPage("new.md", null, "new")), "c2", 1_000));
        assertThat(source.status()).contains(new SourceStatus("c2", FETCHED_AT.plus(Duration.ofHours(30))));
    }

    @Test
    void givesAnOpeningItsCompletePagesWhenAnotherFetchesANewerCommitMeanwhile() throws Exception {
        // Enough pages that, without the source's lock, the read is still under way when the other
        // opening deletes the directory.
        int pages = 2_000;
        TarGz first = archive();
        for (int i = 0; i < pages; i++) {
            first.file("docs/page-" + i + ".md", "first");
        }
        headIs("c1", first);
        GitHubDocumentationSource source = source();
        source.open();
        headIs("c2", archive().file("docs/only.md", "second"));
        CountDownLatch refreshing = clock.signalWhenNextRead();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<OpenResult> readingTheFirst = executor.submit(source::open);
            assertThat(refreshing.await(10, SECONDS)).isTrue();
            clock.advance(Duration.ofHours(30));
            source.open();
            readingTheFirst.get(10, SECONDS);
        } finally {
            executor.shutdownNow();
        }

        assertThat(mode.openings())
                .extracting(RecordingMode.Opening::version, opening -> opening.pages()
                        .size())
                .containsExactlyInAnyOrder(tuple("c1", pages), tuple("c1", pages), tuple("c2", 1));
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
    void keepsItsFingerprintWhateverTheOrderCaseOrRepetitionOfTheFileExtensions() {
        String base = source(settings(REPOSITORY, "main", "docs", List.of(".md", ".mdx")))
                .fingerprint();

        assertThat(List.of(List.of(".mdx", ".md"), List.of(".MD", ".Mdx"), List.of(".md", ".mdx", ".md")))
                .allSatisfy(fileExtensions -> assertThat(source(settings(REPOSITORY, "main", "docs", fileExtensions))
                                .fingerprint())
                        .isEqualTo(base));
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
    void sendsThePromptsOfItsMode() {
        GitHubDocumentationSource source = source();
        assertThat(source.prompts()).isEmpty();

        mode.prompts(AnalysisPromptType.DOCUMENTATION_ROUTING);

        assertThat(source.prompts()).containsExactly(AnalysisPromptType.DOCUMENTATION_ROUTING);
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

    private GitHubDocumentationSource source(DocumentationAnalysisProps.GitHub settings, int targetInputTokens) {
        return source(settings, mode, targetInputTokens);
    }

    private GitHubDocumentationSource source(DocumentationAnalysisProps.GitHub settings, ContextMode contextMode) {
        return source(settings, contextMode, 1_000);
    }

    private GitHubDocumentationSource source(
            DocumentationAnalysisProps.GitHub settings, ContextMode contextMode, int targetInputTokens) {
        DocumentationCopy copy = new DocumentationCopy(gitHub, settings, clock);
        return new GitHubDocumentationSource(copy, settings, contextMode, targetInputTokens);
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
                5_000);
    }

    private Path heldDirectory() throws IOException {
        try (DirectoryStream<Path> copies =
                Files.newDirectoryStream(temp.resolve("documentation-analysis"), "copy-*")) {
            List<Path> held = new ArrayList<>();
            copies.forEach(held::add);
            assertThat(held).hasSize(1);
            return held.getFirst();
        }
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

        record Opening(List<DocumentationPage> pages, String version, int targetInputTokens) {}

        private final String label;
        private String fingerprint;
        private @Nullable RuntimeException fingerprintFailure;
        private List<AnalysisPromptType> prompts = List.of();
        private final List<Opening> openings = new CopyOnWriteArrayList<>();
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

        void prompts(AnalysisPromptType... prompts) {
            this.prompts = List.of(prompts);
        }

        @Override
        public List<AnalysisPromptType> prompts() {
            return prompts;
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
        public OpenResult open(List<DocumentationPage> pages, String version, int targetInputTokens) {
            openings.add(new Opening(pages, version, targetInputTokens));
            return answer;
        }
    }

    private static final class SignallingClock extends Clock {
        private volatile Instant now;
        private volatile @Nullable CountDownLatch nextRead;

        SignallingClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        CountDownLatch signalWhenNextRead() {
            CountDownLatch read = new CountDownLatch(1);
            nextRead = read;
            return read;
        }

        @Override
        public Instant instant() {
            Instant read = now;
            CountDownLatch signal = nextRead;
            if (signal != null) {
                signal.countDown();
            }
            return read;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
