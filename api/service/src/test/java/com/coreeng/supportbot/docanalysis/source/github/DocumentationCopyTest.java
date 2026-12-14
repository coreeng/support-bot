package com.coreeng.supportbot.docanalysis.source.github;

import static com.coreeng.supportbot.docanalysis.source.github.ArchiveExtractorTest.filesIn;
import static com.coreeng.supportbot.docanalysis.source.github.TarGz.archive;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import com.coreeng.supportbot.github.GitHubApiException;
import com.coreeng.supportbot.github.GitHubClient;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.util.unit.DataSize;

class DocumentationCopyTest {

    private static final String REPOSITORY = "example-org/docs";
    private static final Instant START = Instant.parse("2026-11-02T09:00:00Z");
    private static final Set<PosixFilePermission> OWNER_ONLY = PosixFilePermissions.fromString("rwx------");

    @TempDir
    Path temp;

    private final GitHubClient gitHub = mock(GitHubClient.class);
    private final MutableClock clock = new MutableClock(START);

    @Test
    void fetchesWhenNoCopyIsHeldAndExposesTheCommitAndFetchTime() throws IOException {
        headIs("c1", archive().file("docs/billing/invoices.md", "invoices").file("README.md", "readme"));

        HeldCopy copy = newCopy().refresh().orElseThrow();

        assertThat(copy.commit()).isEqualTo("c1");
        assertThat(copy.fetchedAt()).isEqualTo(START);
        assertThat(filesIn(copy.directory())).containsExactly("billing/invoices.md");
        assertThat(copy.directory().resolve("billing/invoices.md")).hasContent("invoices");
    }

    @Test
    void usesARecentCopyWithoutContactingGitHub() {
        headIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        HeldCopy fetched = documentation.refresh().orElseThrow();
        clock.advance(Duration.ofHours(3));

        assertThat(documentation.refresh()).contains(fetched);
        verify(gitHub, times(1)).getBranchHeadCommit(REPOSITORY, "main");
    }

    @Test
    void onlyUpdatesTheFetchTimeOfAnExpiredCopyWhenTheBranchHasNotMoved() {
        headIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        HeldCopy fetched = documentation.refresh().orElseThrow();
        clock.advance(Duration.ofHours(30));

        HeldCopy refreshed = documentation.refresh().orElseThrow();

        assertThat(refreshed.commit()).isEqualTo("c1");
        assertThat(refreshed.fetchedAt()).isEqualTo(START.plus(Duration.ofHours(30)));
        assertThat(refreshed.directory()).isEqualTo(fetched.directory());
        verify(gitHub, times(1)).downloadArchive(eq(REPOSITORY), anyString(), any());
    }

    @Test
    void replacesAnExpiredCopyWhenTheBranchHasMoved() throws IOException {
        headIs("c1", archive().file("docs/old.md", "old"));
        DocumentationCopy documentation = newCopy();
        HeldCopy first = documentation.refresh().orElseThrow();
        clock.advance(Duration.ofHours(30));
        headIs("c2", archive().file("docs/new.md", "new"));

        HeldCopy second = documentation.refresh().orElseThrow();

        assertThat(second.commit()).isEqualTo("c2");
        assertThat(filesIn(second.directory())).containsExactly("new.md");
        assertThat(first.directory()).doesNotExist();
        assertThat(documentation.current()).contains(second);
    }

    @Test
    void fallsBackToAnExpiredCopyWhenGitHubCannotBeReached() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        HeldCopy fetched = documentation.refresh().orElseThrow();
        clock.advance(Duration.ofHours(30));
        when(gitHub.getBranchHeadCommit(REPOSITORY, "main")).thenThrow(new GitHubApiException(0, "unreachable"));

        assertThat(documentation.refresh()).contains(fetched);
        assertThat(filesIn(fetched.directory())).containsExactly("index.md");
    }

    @Test
    void holdsNothingWhenGitHubCannotBeReachedAndNoCopyIsHeld() {
        when(gitHub.getBranchHeadCommit(REPOSITORY, "main")).thenThrow(new GitHubApiException(503, "unavailable"));

        DocumentationCopy documentation = newCopy();

        assertThat(documentation.refresh()).isEmpty();
        assertThat(documentation.current()).isEmpty();
    }

    @Test
    void waitsBeforeFetchingAgainAfterAFailedFetch() {
        when(gitHub.getBranchHeadCommit(REPOSITORY, "main"))
                .thenThrow(new GitHubApiException(429, "rate limited"))
                .thenReturn("c1");
        downloadIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        assertThat(documentation.refresh()).isEmpty();

        clock.advance(DocumentationCopy.MAX_FETCH_RETRY_DELAY.minusSeconds(1));
        assertThat(documentation.refresh()).isEmpty();
        verify(gitHub, times(1)).getBranchHeadCommit(REPOSITORY, "main");

        clock.advance(Duration.ofSeconds(1));
        assertThat(documentation.refresh()).isPresent();
    }

    @Test
    void keepsUsingAnExpiredCopyWithoutFetchingForAWhileAfterAFailedRefresh() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        HeldCopy held = documentation.refresh().orElseThrow();
        clock.advance(Duration.ofHours(30));
        when(gitHub.getBranchHeadCommit(REPOSITORY, "main")).thenThrow(new GitHubApiException(503, "unavailable"));
        assertThat(documentation.refresh()).contains(held);

        clock.advance(Duration.ofMinutes(10));

        assertThat(documentation.refresh()).contains(held);
        verify(gitHub, times(2)).getBranchHeadCommit(REPOSITORY, "main");
        assertThat(filesIn(held.directory())).containsExactly("index.md");
    }

    @Test
    void waitsNoLongerThanMaxCopyAgeAfterAFailedFetch() {
        when(gitHub.getBranchHeadCommit(REPOSITORY, "main"))
                .thenThrow(new GitHubApiException(503, "unavailable"))
                .thenReturn("c1");
        downloadIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy(settings(Duration.ofMinutes(5)));
        assertThat(documentation.refresh()).isEmpty();

        clock.advance(Duration.ofMinutes(5));

        assertThat(documentation.refresh()).isPresent();
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void createsTheCopyLocationForTheBotsUserAlone() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));

        assertThat(newCopy().refresh()).isPresent();

        assertThat(Files.getPosixFilePermissions(location())).isEqualTo(OWNER_ONLY);
    }

    @Test
    void createsTheCopyLocationAgainWhenItIsGone() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        assertThat(documentation.refresh()).isPresent();
        deleteCopyLocation();
        clock.advance(Duration.ofHours(30));

        HeldCopy refetched = documentation.refresh().orElseThrow();

        assertOnlyTheHeldCopyIsOnDisk(refetched);
    }

    @ParameterizedTest
    @ValueSource(strings = {"rwxr-xr-x", "rwx---r--", "rwxrwx---", "rwxrwxrwx"})
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void refusesAtStartupACopyLocationOthersCanOpen(String permissions) throws IOException {
        Files.createDirectory(location());
        Files.setPosixFilePermissions(location(), PosixFilePermissions.fromString(permissions));

        assertThatThrownBy(this::newCopy)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("documentation-analysis.source.github.copy-location cannot be used")
                .hasMessageContaining("chmod 700");
        verifyNoInteractions(gitHub);
    }

    @Test
    void refusesAtStartupACopyLocationThatIsNotADirectory() throws IOException {
        Files.writeString(location(), "not a directory");

        assertThatThrownBy(this::newCopy)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("documentation-analysis.source.github.copy-location cannot be used")
                .hasMessageContaining("is not a directory");
    }

    @Test
    void keepsTheCopyHeldWhenTheNewOneIsOverTheSizeLimit() throws IOException {
        assertTheCopyHeldSurvives(archive().file("docs/huge.md", 2_000));
    }

    @Test
    void keepsTheCopyHeldWhenTheNewOneIsOverTheFileLimit() throws IOException {
        TarGz tooMany = archive();
        for (int i = 0; i < 4; i++) {
            tooMany.file("docs/page-" + i + ".md", "page");
        }
        assertTheCopyHeldSurvives(tooMany);
    }

    @Test
    void keepsTheCopyHeldWhenTheDownloadBreaksPartWay() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        HeldCopy held = documentation.refresh().orElseThrow();
        clock.advance(Duration.ofHours(30));
        byte[] next = archive().file("docs/a.md", 300).file("docs/b.md", 300).build();
        when(gitHub.getBranchHeadCommit(REPOSITORY, "main")).thenReturn("c2");
        when(gitHub.downloadArchive(eq(REPOSITORY), eq("c2"), any()))
                .thenAnswer(invocation ->
                        streamTo(invocation, new BreaksAfter(new ByteArrayInputStream(next), next.length / 2)));

        assertThat(documentation.refresh()).contains(held);
        assertOnlyTheHeldCopyIsOnDisk(held);
    }

    @Test
    void reusesTheCopyOnDiskAfterARestart() {
        headIs("c1", archive().file("docs/index.md", "index"));
        HeldCopy fetched = newCopy().refresh().orElseThrow();
        clock.advance(Duration.ofHours(1));

        DocumentationCopy restarted = newCopy();

        assertThat(restarted.current()).contains(fetched);
        assertThat(restarted.refresh()).contains(fetched);
        verify(gitHub, times(1)).getBranchHeadCommit(REPOSITORY, "main");
    }

    @Test
    void fetchesTheCurrentVersionAfterARestartThatLostTheCopy() throws IOException {
        headIs("c1", archive().file("docs/old.md", "old"));
        assertThat(newCopy().refresh()).isPresent();
        deleteCopyLocation();
        headIs("c2", archive().file("docs/new.md", "new"));

        DocumentationCopy restarted = newCopy();
        assertThat(restarted.current()).isEmpty();
        HeldCopy refetched = restarted.refresh().orElseThrow();

        assertThat(refetched.commit()).isEqualTo("c2");
        assertThat(filesIn(refetched.directory())).containsExactly("new.md");
    }

    @Test
    void doesNotReuseACopyMadeFromAnotherRepository() {
        headIs("c1", archive().file("docs/index.md", "index"));
        assertThat(newCopy().refresh()).isPresent();

        assertThat(newCopy(settings("example-org/handbook")).current()).isEmpty();
    }

    @Test
    void doesNotReuseACopyMadeFromAnotherBranch() {
        headIs("c1", archive().file("docs/index.md", "index"));
        assertThat(newCopy().refresh()).isPresent();

        assertThat(newCopy(settings(REPOSITORY, "release", "docs", List.of(".md")))
                        .current())
                .isEmpty();
    }

    @Test
    void doesNotReuseACopyMadeFromAnotherPath() {
        headIs("c1", archive().file("docs/index.md", "index"));
        assertThat(newCopy().refresh()).isPresent();

        assertThat(newCopy(settings(REPOSITORY, "main", "handbook", List.of(".md")))
                        .current())
                .isEmpty();
    }

    @Test
    void doesNotReuseACopyMadeWithOtherFileExtensions() {
        headIs("c1", archive().file("docs/index.md", "index"));
        assertThat(newCopy().refresh()).isPresent();

        assertThat(newCopy(settings(REPOSITORY, "main", "docs", List.of(".md", ".mdx")))
                        .current())
                .isEmpty();
    }

    @Test
    void removesWhatAnInterruptedFetchLeftBehind() throws IOException {
        createOwnerOnlyLocation();
        Files.createDirectories(location().resolve("incoming/billing"));
        Files.writeString(location().resolve("incoming/billing/half.md"), "half");
        Files.createDirectories(location().resolve("copy-orphan"));
        Files.writeString(location().resolve("copy-orphan/old.md"), "old");
        headIs("c1", archive().file("docs/index.md", "index"));

        HeldCopy fetched = newCopy().refresh().orElseThrow();

        assertOnlyTheHeldCopyIsOnDisk(fetched);
    }

    @Test
    void removesAnOrphanCopyWhenItReplacesTheCopyHeld() throws IOException {
        headIs("c1", archive().file("docs/old.md", "old"));
        DocumentationCopy documentation = newCopy();
        assertThat(documentation.refresh()).isPresent();
        Files.createDirectories(location().resolve("copy-orphan"));
        clock.advance(Duration.ofHours(30));
        headIs("c2", archive().file("docs/index.md", "index"));

        HeldCopy second = documentation.refresh().orElseThrow();

        assertOnlyTheHeldCopyIsOnDisk(second);
    }

    @Test
    void startsWithoutACopyAndFetchesWhenThePointerIsCorrupt() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        assertThat(newCopy().refresh()).isPresent();
        Files.writeString(pointer(), "directory=copy-\\uZZZZ\n");

        assertItStartsWithoutACopyAndFetches();
    }

    @Test
    void startsWithoutACopyAndFetchesWhenThePointerIsEmpty() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        assertThat(newCopy().refresh()).isPresent();
        Files.writeString(pointer(), "");

        assertItStartsWithoutACopyAndFetches();
    }

    @Test
    void startsWithoutACopyAndFetchesWhenThePointerHasNoReadableFetchTime() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        assertThat(newCopy().refresh()).isPresent();
        Files.writeString(pointer(), Files.readString(pointer()).replaceAll("(?m)^fetched-at=.*$", "fetched-at=soon"));

        assertItStartsWithoutACopyAndFetches();
    }

    @Test
    void startsWithoutACopyAndFetchesWhenThePointerNamesAMissingDirectory() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        HeldCopy lost = newCopy().refresh().orElseThrow();
        deleteRecursively(lost.directory());

        assertItStartsWithoutACopyAndFetches();
    }

    @Test
    void keepsTheCopyHeldWhenThePointerCannotBeWritten() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        HeldCopy held = documentation.refresh().orElseThrow();
        clock.advance(Duration.ofHours(30));
        headIs("c2", archive().file("docs/new.md", "new"));
        Path inTheWay = Files.createDirectory(location().resolve("copy.properties.tmp"));

        assertThat(documentation.refresh()).contains(held);
        assertThat(newCopy().current()).contains(held);
        Files.delete(inTheWay);
        assertOnlyTheHeldCopyIsOnDisk(held);
    }

    @Test
    void holdsNothingAndLeavesNoCopyWhenTheFirstPointerCannotBeWritten() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        createOwnerOnlyLocation();
        Files.createDirectories(location().resolve("copy.properties.tmp"));

        DocumentationCopy documentation = newCopy();

        assertThat(documentation.refresh()).isEmpty();
        try (var entries = Files.list(location())) {
            assertThat(entries.map(entry -> entry.getFileName().toString())).containsExactly("copy.properties.tmp");
        }
    }

    @Test
    void fetchesAgainWhenTheCopyHeldWasDeletedAndTheBranchHasNotMoved() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        HeldCopy lost = documentation.refresh().orElseThrow();
        deleteRecursively(lost.directory());
        clock.advance(Duration.ofHours(30));

        HeldCopy refetched = documentation.refresh().orElseThrow();

        assertThat(refetched.commit()).isEqualTo("c1");
        assertThat(refetched.directory()).isNotEqualTo(lost.directory());
        assertOnlyTheHeldCopyIsOnDisk(refetched);
        verify(gitHub, times(2)).downloadArchive(eq(REPOSITORY), eq("c1"), any());
    }

    @Test
    void fetchesAgainWhenTheDirectoryOfARecentCopyIsGone() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        HeldCopy lost = documentation.refresh().orElseThrow();
        deleteRecursively(lost.directory());

        HeldCopy refetched = documentation.refresh().orElseThrow();

        assertThat(refetched.commit()).isEqualTo("c1");
        assertThat(filesIn(refetched.directory())).containsExactly("index.md");
        assertOnlyTheHeldCopyIsOnDisk(refetched);
        verify(gitHub, times(2)).downloadArchive(eq(REPOSITORY), eq("c1"), any());
    }

    @Test
    void holdsNothingWhenTheDirectoryOfTheCopyHeldIsGoneAndCannotBeFetchedAgain() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        HeldCopy lost = documentation.refresh().orElseThrow();
        deleteRecursively(lost.directory());
        when(gitHub.getBranchHeadCommit(REPOSITORY, "main")).thenThrow(new GitHubApiException(503, "unavailable"));

        assertThat(documentation.refresh()).isEmpty();
        assertThat(documentation.current()).isEmpty();
    }

    @Test
    void holdsNothingWhileWaitingAfterAFailedFetchOnceTheDirectoryOfTheCopyHeldIsGone() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        HeldCopy held = documentation.refresh().orElseThrow();
        clock.advance(Duration.ofHours(30));
        when(gitHub.getBranchHeadCommit(REPOSITORY, "main")).thenThrow(new GitHubApiException(503, "unavailable"));
        assertThat(documentation.refresh()).contains(held);
        deleteRecursively(held.directory());

        clock.advance(Duration.ofMinutes(10));

        assertThat(documentation.refresh()).isEmpty();
        assertThat(documentation.current()).isEmpty();
        verify(gitHub, times(2)).getBranchHeadCommit(REPOSITORY, "main");
    }

    @Test
    void fallsBackToTheCopyHeldWhenTheFetchFailsUnexpectedly() throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        HeldCopy held = documentation.refresh().orElseThrow();
        clock.advance(Duration.ofHours(30));
        when(gitHub.getBranchHeadCommit(REPOSITORY, "main")).thenReturn("c2");
        when(gitHub.downloadArchive(eq(REPOSITORY), eq("c2"), any()))
                .thenThrow(new InvalidPathException(
                        "docs/caf\u00e9.md", "Malformed input or input contains unmappable characters"));

        assertThat(documentation.refresh()).contains(held);
        assertOnlyTheHeldCopyIsOnDisk(held);
    }

    @Test
    void fetchesOnceWhenTwoThreadsRefreshAtOnce() throws Exception {
        byte[] bytes = archive().file("docs/index.md", "index").build();
        CountDownLatch firstIsFetching = new CountDownLatch(1);
        CountDownLatch secondIsWaiting = new CountDownLatch(1);
        when(gitHub.getBranchHeadCommit(REPOSITORY, "main")).thenAnswer(invocation -> {
            firstIsFetching.countDown();
            assertThat(secondIsWaiting.await(10, TimeUnit.SECONDS)).isTrue();
            return "c1";
        });
        when(gitHub.downloadArchive(eq(REPOSITORY), eq("c1"), any()))
                .thenAnswer(invocation -> streamTo(invocation, new ByteArrayInputStream(bytes)));
        DocumentationCopy documentation = newCopy();
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<Optional<HeldCopy>> first = threads.submit(documentation::refresh);
            assertThat(firstIsFetching.await(10, TimeUnit.SECONDS)).isTrue();
            AtomicReference<Thread> second = new AtomicReference<>();
            Future<Optional<HeldCopy>> other = threads.submit(() -> {
                second.set(Thread.currentThread());
                return documentation.refresh();
            });
            await().atMost(Duration.ofSeconds(10))
                    .until(() -> second.get() != null && second.get().getState() == Thread.State.BLOCKED);
            secondIsWaiting.countDown();

            HeldCopy fetched = first.get(10, TimeUnit.SECONDS).orElseThrow();
            assertThat(other.get(10, TimeUnit.SECONDS)).contains(fetched);
            assertOnlyTheHeldCopyIsOnDisk(fetched);
            verify(gitHub, times(1)).getBranchHeadCommit(REPOSITORY, "main");
            verify(gitHub, times(1)).downloadArchive(eq(REPOSITORY), eq("c1"), any());
        } finally {
            secondIsWaiting.countDown();
            threads.shutdownNow();
        }
    }

    @Test
    void doesNotContactGitHubToReportTheCopyHeld() {
        assertThat(newCopy().current()).isEmpty();
        verifyNoInteractions(gitHub);
    }

    private void assertItStartsWithoutACopyAndFetches() throws IOException {
        headIs("c2", archive().file("docs/index.md", "index"));

        DocumentationCopy restarted = newCopy();
        assertThat(restarted.current()).isEmpty();
        HeldCopy refetched = restarted.refresh().orElseThrow();

        assertThat(refetched.commit()).isEqualTo("c2");
        assertOnlyTheHeldCopyIsOnDisk(refetched);
    }

    private void assertTheCopyHeldSurvives(TarGz rejected) throws IOException {
        headIs("c1", archive().file("docs/index.md", "index"));
        DocumentationCopy documentation = newCopy();
        HeldCopy held = documentation.refresh().orElseThrow();
        clock.advance(Duration.ofHours(30));
        headIs("c2", rejected);

        assertThat(documentation.refresh()).contains(held);
        assertThat(newCopy().current()).contains(held);
        assertOnlyTheHeldCopyIsOnDisk(held);
    }

    private void assertOnlyTheHeldCopyIsOnDisk(HeldCopy held) throws IOException {
        assertThat(filesIn(held.directory())).containsExactly("index.md");
        try (var entries = Files.list(location())) {
            assertThat(entries.map(entry -> entry.getFileName().toString()))
                    .containsExactlyInAnyOrder(
                            "copy.properties", held.directory().getFileName().toString());
        }
    }

    private void headIs(String commit, TarGz archive) {
        when(gitHub.getBranchHeadCommit(REPOSITORY, "main")).thenReturn(commit);
        downloadIs(commit, archive);
    }

    private void downloadIs(String commit, TarGz archive) {
        byte[] bytes = archive.build();
        when(gitHub.downloadArchive(eq(REPOSITORY), eq(commit), any()))
                .thenAnswer(invocation -> streamTo(invocation, new ByteArrayInputStream(bytes)));
    }

    /** As {@link GitHubClient#downloadArchive} does, a failure of the reader comes out unchecked. */
    private static Object streamTo(InvocationOnMock downloadArchive, InputStream archive) {
        try {
            return downloadArchive.<GitHubClient.ArchiveReader<?>>getArgument(2).read(archive);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private DocumentationCopy newCopy() {
        return newCopy(settings(REPOSITORY));
    }

    private DocumentationCopy newCopy(DocumentationAnalysisProps.GitHub settings) {
        return new DocumentationCopy(gitHub, settings, clock);
    }

    private DocumentationAnalysisProps.GitHub settings(String repository) {
        return settings(repository, "main", "docs", List.of(".md"));
    }

    private DocumentationAnalysisProps.GitHub settings(Duration maxCopyAge) {
        return settings(REPOSITORY, "main", "docs", List.of(".md"), maxCopyAge);
    }

    private DocumentationAnalysisProps.GitHub settings(
            String repository, String branch, String path, List<String> fileExtensions) {
        return settings(repository, branch, path, fileExtensions, Duration.ofHours(24));
    }

    private DocumentationAnalysisProps.GitHub settings(
            String repository, String branch, String path, List<String> fileExtensions, Duration maxCopyAge) {
        return new DocumentationAnalysisProps.GitHub(
                repository,
                branch,
                path,
                fileExtensions,
                location().toString(),
                maxCopyAge,
                DataSize.ofBytes(1_000),
                3);
    }

    private Path location() {
        return temp.resolve("documentation-analysis");
    }

    /** As an operator would make it: readable by the bot's user alone. */
    private void createOwnerOnlyLocation() throws IOException {
        if (location().getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createDirectory(location(), PosixFilePermissions.asFileAttribute(OWNER_ONLY));
        } else {
            Files.createDirectory(location());
        }
    }

    private Path pointer() {
        return location().resolve("copy.properties");
    }

    private void deleteCopyLocation() throws IOException {
        deleteRecursively(location());
    }

    private static void deleteRecursively(Path directory) throws IOException {
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    private static final class BreaksAfter extends FilterInputStream {
        private long remaining;

        BreaksAfter(InputStream in, long bytes) {
            super(in);
            this.remaining = bytes;
        }

        @Override
        public int read() throws IOException {
            if (remaining-- <= 0) {
                throw new IOException("connection reset");
            }
            return super.read();
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (remaining <= 0) {
                throw new IOException("connection reset");
            }
            int read = super.read(buffer, offset, (int) Math.min(length, remaining));
            remaining -= Math.max(read, 0);
            return read;
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }
    }
}
