package com.coreeng.supportbot.docanalysis.source.github;

import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import com.coreeng.supportbot.github.GitHubClient;
import com.sun.security.auth.module.UnixSystem;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;

/**
 * The copy of the documentation repository the bot keeps under {@code copy-location}. Each fetch
 * writes a new {@code copy-*} directory; {@code copy.properties} names the one in use, and is
 * replaced only once that directory is complete. The copy survives a restart of the bot and is
 * reused while it was made from the same repository, branch, path and file extensions.
 *
 * <p>On a POSIX file system, {@code copy-location} is created readable by the bot's user alone. An
 * existing one is refused unless that user owns it. When others had access, it is emptied and
 * narrowed to that user, so a copy found in it is fetched again rather than trusted, after a
 * restart too.
 */
@Slf4j
final class DocumentationCopy {

    private static final String POINTER = "copy.properties";
    private static final String COPY_PREFIX = "copy-";
    private static final String INCOMING = "incoming";

    /** The longest wait after a failed fetch before the next is tried; shorter when {@code max-copy-age} is. */
    static final Duration MAX_FETCH_RETRY_DELAY = Duration.ofMinutes(15);

    private static final EnumSet<PosixFilePermission> OWNER_ONLY = EnumSet.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE);

    private final GitHubClient gitHub;
    private final DocumentationAnalysisProps.GitHub settings;
    private final Clock clock;
    private final Path location;
    private final String origin;
    private final ArchiveExtractor extractor;
    private final Duration fetchRetryDelay;
    private volatile @Nullable HeldCopy held;
    private @Nullable Instant failedAt;

    DocumentationCopy(GitHubClient gitHub, DocumentationAnalysisProps.GitHub settings, Clock clock) {
        this.gitHub = gitHub;
        this.settings = settings;
        this.clock = clock;
        this.location = Path.of(settings.copyLocation()).toAbsolutePath().normalize();
        this.origin = String.join(
                " ",
                settings.repository(),
                settings.branch(),
                settings.path(),
                String.join(",", settings.fileExtensions()));
        this.extractor = new ArchiveExtractor(
                settings.path(),
                settings.fileExtensions(),
                settings.maxCopySize().toBytes(),
                settings.maxFiles());
        this.fetchRetryDelay = settings.maxCopyAge().compareTo(MAX_FETCH_RETRY_DELAY) < 0
                ? settings.maxCopyAge()
                : MAX_FETCH_RETRY_DELAY;
        boolean trusted;
        try {
            trusted = !Files.exists(location) || secureLocation();
        } catch (IOException e) {
            throw new IllegalStateException(
                    "documentation-analysis.source.github.copy-location " + location + " cannot be used", e);
        }
        this.held = trusted ? load() : null;
    }

    /** The copy held now. Never contacts GitHub. */
    Optional<HeldCopy> current() {
        return Optional.ofNullable(held);
    }

    /**
     * Fetches when no copy is held or it is older than {@code max-copy-age}, downloading only when
     * the branch has moved. When that fails, the copy held before is still used, however old, and
     * no fetch is tried again for the shorter of {@code max-copy-age} and {@link
     * #MAX_FETCH_RETRY_DELAY}.
     *
     * @return the copy to read from; empty only when none is held and no fetch has succeeded
     */
    synchronized Optional<HeldCopy> refresh() {
        HeldCopy before = held;
        Instant now = clock.instant();
        if (before != null && now.isBefore(before.fetchedAt().plus(settings.maxCopyAge()))) {
            return Optional.of(before);
        }
        if (failedAt != null && now.isBefore(failedAt.plus(fetchRetryDelay))) {
            return Optional.ofNullable(before);
        }
        try {
            held = fetch(before);
            failedAt = null;
        } catch (IOException | RuntimeException e) {
            failedAt = clock.instant();
            if (before == null) {
                log.atWarn()
                        .setCause(e)
                        .log("Could not fetch the documentation from {}; no copy is held", settings.repository());
            } else {
                log.atWarn()
                        .setCause(e)
                        .log(
                                "Could not refresh the documentation from {}; using the copy of commit {} fetched at {}",
                                settings.repository(),
                                before.commit(),
                                before.fetchedAt());
            }
        }
        return Optional.ofNullable(held);
    }

    private HeldCopy fetch(@Nullable HeldCopy current) throws IOException {
        HeldCopy before = current;
        if (!createLocation()) {
            // Opened to others since startup, the copy held may have been changed: it is no longer
            // used, even when this fetch fails.
            held = null;
            before = null;
        }
        String commit = gitHub.getBranchHeadCommit(settings.repository(), settings.branch());
        Instant now = clock.instant();
        if (before != null && before.commit().equals(commit) && Files.isDirectory(before.directory())) {
            writePointer(before.directory(), commit, now);
            return new HeldCopy(commit, now, before.directory());
        }
        removeLeftovers(before);
        Path incoming = location.resolve(INCOMING);
        Files.createDirectory(incoming);
        try {
            int files = gitHub.downloadArchive(
                    settings.repository(), commit, archive -> extractor.extract(archive, incoming));
            Path directory = location.resolve(COPY_PREFIX + UUID.randomUUID());
            Files.move(incoming, directory, StandardCopyOption.ATOMIC_MOVE);
            try {
                writePointer(directory, commit, now);
            } catch (IOException e) {
                deleteRecursively(directory);
                throw e;
            }
            if (before != null) {
                deleteReplaced(before.directory());
            }
            log.atInfo().log(
                    "Fetched {} documentation files from {} at commit {}", files, settings.repository(), commit);
            return new HeldCopy(commit, now, directory);
        } finally {
            deleteRecursively(incoming);
        }
    }

    /**
     * Creates {@code copy-location} owner-only, or makes sure the one there may be used.
     *
     * @return whether a copy in it can be trusted
     */
    private boolean createLocation() throws IOException {
        Path parent = location.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        boolean posix = location.getFileSystem().supportedFileAttributeViews().contains("posix");
        try {
            if (posix) {
                Files.createDirectory(location, PosixFilePermissions.asFileAttribute(OWNER_ONLY));
            } else {
                Files.createDirectory(location);
            }
            return true;
        } catch (FileAlreadyExistsException e) {
            return secureLocation();
        }
    }

    /**
     * Refuses an existing {@code copy-location} the bot's user does not own. When others had
     * access, empties it and narrows its permissions to that user. Does nothing on a file system
     * without POSIX permissions.
     *
     * @return whether only the bot's user had access, so a copy in it can be trusted
     * @throws IOException when it is not a directory, the bot's user does not own it or it cannot
     *     be emptied
     */
    private boolean secureLocation() throws IOException {
        if (!Files.isDirectory(location)) {
            throw new IOException(location + " is not a directory");
        }
        if (!location.getFileSystem().supportedFileAttributeViews().contains("unix")) {
            return true;
        }
        long owner = ((Number) Files.getAttribute(location, "unix:uid")).longValue();
        long bot = new UnixSystem().getUid();
        if (owner != bot) {
            throw new IOException(location + " is owned by user " + owner + ", not by the bot's user " + bot);
        }
        if (Files.getPosixFilePermissions(location).equals(OWNER_ONLY)) {
            return true;
        }
        // Emptied first so that a restart before the narrowing finds nothing to trust. That can
        // fall short, as a sticky bit keeps others' files until the narrowing clears it, so it is
        // emptied again after, when others can no longer add files and a failure is not ignored.
        try {
            deleteContents(location);
        } catch (IOException e) {
            log.atDebug().setCause(e).log("Could not empty {} before restricting it", location);
        }
        Files.setPosixFilePermissions(location, OWNER_ONLY);
        deleteContents(location);
        log.atWarn().log("Emptied {} and restricted it to the bot's user; the copy is fetched again", location);
        return false;
    }

    private static void deleteContents(Path directory) throws IOException {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                deleteRecursively(entry);
            }
        }
    }

    private @Nullable HeldCopy load() {
        try {
            return readPointer();
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException | IllegalArgumentException | DateTimeException e) {
            log.atWarn().setCause(e).log("Could not read the documentation copy in {}; it will be fetched", location);
            return null;
        }
    }

    private @Nullable HeldCopy readPointer() throws IOException {
        Properties pointer = new Properties();
        try (InputStream in = Files.newInputStream(location.resolve(POINTER))) {
            pointer.load(in);
        }
        String name = pointer.getProperty("directory", "");
        String commit = pointer.getProperty("commit", "");
        Path directory = location.resolve(name);
        if (!origin.equals(pointer.getProperty("origin"))
                || !name.startsWith(COPY_PREFIX)
                || name.contains("/")
                || commit.isBlank()
                || !Files.isDirectory(directory)) {
            return null;
        }
        return new HeldCopy(commit, Instant.parse(pointer.getProperty("fetched-at", "")), directory);
    }

    private void writePointer(Path directory, String commit, Instant fetchedAt) throws IOException {
        Properties pointer = new Properties();
        pointer.setProperty("origin", origin);
        pointer.setProperty("directory", directory.getFileName().toString());
        pointer.setProperty("commit", commit);
        pointer.setProperty("fetched-at", fetchedAt.toString());
        Path written = location.resolve(POINTER + ".tmp");
        try (OutputStream out = Files.newOutputStream(written)) {
            pointer.store(out, null);
        }
        Files.move(written, location.resolve(POINTER), StandardCopyOption.ATOMIC_MOVE);
    }

    /** Removes what an interrupted fetch or a copy that failed to delete left behind. */
    private void removeLeftovers(@Nullable HeldCopy before) throws IOException {
        deleteRecursively(location.resolve(INCOMING));
        try (DirectoryStream<Path> copies = Files.newDirectoryStream(location, COPY_PREFIX + "*")) {
            for (Path copy : copies) {
                if (before == null || !copy.equals(before.directory())) {
                    deleteRecursively(copy);
                }
            }
        }
    }

    /** The new copy is in use by now, so a failure here leaves a leftover rather than failing the fetch. */
    private static void deleteReplaced(Path directory) {
        try {
            deleteRecursively(directory);
        } catch (IOException e) {
            log.atWarn().setCause(e).log("Could not delete the replaced documentation copy {}", directory);
        }
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, @Nullable IOException e) throws IOException {
                if (e != null) {
                    throw e;
                }
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
