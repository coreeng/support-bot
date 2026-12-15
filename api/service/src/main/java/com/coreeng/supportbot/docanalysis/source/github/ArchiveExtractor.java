package com.coreeng.supportbot.docanalysis.source.github;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;

/**
 * Writes the documentation files of a GitHub repository archive into a directory. GitHub puts every
 * entry under one top-level directory, which is dropped along with the documentation path.
 */
final class ArchiveExtractor {

    /**
     * The whole repository unpacked, files left out included. Far above a documentation repository;
     * it stops a crafted archive that unpacks without end.
     */
    static final long MAX_UNPACKED_BYTES = 4L * 1024 * 1024 * 1024;

    /**
     * The headers before one entry's content, long names and extended headers included. The tar
     * reader holds these in memory, so without a limit one crafted header could exhaust the heap.
     */
    static final long MAX_HEADER_BYTES = 1024 * 1024;

    private final List<String> documentationPath;
    private final List<String> fileExtensions;
    private final long maxBytes;
    private final int maxFiles;
    private final long maxUnpackedBytes;

    /** @param documentationPath relative, without {@code .} or {@code ..} segments; empty for the root */
    ArchiveExtractor(String documentationPath, List<String> fileExtensions, long maxBytes, int maxFiles) {
        this(documentationPath, fileExtensions, maxBytes, maxFiles, MAX_UNPACKED_BYTES);
    }

    ArchiveExtractor(
            String documentationPath, List<String> fileExtensions, long maxBytes, int maxFiles, long maxUnpackedBytes) {
        this.documentationPath = segments(documentationPath);
        this.fileExtensions = fileExtensions.stream()
                .map(extension -> extension.toLowerCase(Locale.ROOT))
                .toList();
        this.maxBytes = maxBytes;
        this.maxFiles = maxFiles;
        this.maxUnpackedBytes = maxUnpackedBytes;
    }

    /**
     * @param target an empty directory
     * @return the number of files written
     * @throws ArchiveRejectedException when the kept files exceed the size or file limit, the
     *     archive unpacks to more than {@link #MAX_UNPACKED_BYTES} or an entry's headers exceed
     *     {@link #MAX_HEADER_BYTES}
     */
    int extract(InputStream gzippedTar, Path target) throws IOException {
        Path root = target.toAbsolutePath().normalize();
        int files = 0;
        long bytes = 0;
        Unpacked unpacked = new Unpacked(new GZIPInputStream(gzippedTar), maxUnpackedBytes);
        try (TarArchiveInputStream tar = new TarArchiveInputStream(unpacked)) {
            TarArchiveEntry entry = null;
            while (true) {
                if (entry != null) {
                    // Reading the next entry would skip what is left of this one. Read here, that
                    // content counts against the whole archive only, so the header limit sees headers.
                    tar.transferTo(OutputStream.nullOutputStream());
                }
                unpacked.startHeaders();
                entry = tar.getNextEntry();
                unpacked.endHeaders();
                if (entry == null) {
                    break;
                }
                // The tar reader makes up the gaps of a sparse entry instead of reading them, so
                // they would get past the count of what the archive unpacks to. GitHub's archives
                // hold no sparse entries.
                if (entry.isSparse()) {
                    throw new ArchiveRejectedException("the archive holds a sparse entry");
                }
                Optional<Path> kept = keptPath(entry);
                if (kept.isEmpty()) {
                    continue;
                }
                files++;
                if (files > maxFiles) {
                    throw new ArchiveRejectedException(
                            "the documentation has more files than max-files allows (" + maxFiles + ")");
                }
                Path file = root.resolve(kept.get()).normalize();
                if (!file.startsWith(root)) {
                    throw new ArchiveRejectedException("an archive entry would fall outside the copy");
                }
                Files.createDirectories(file.getParent());
                bytes += write(tar, file, maxBytes - bytes);
            }
        }
        return files;
    }

    private Optional<Path> keptPath(TarArchiveEntry entry) {
        byte type = entry.getLinkFlag();
        if (type != TarConstants.LF_NORMAL && type != TarConstants.LF_OLDNORM) {
            return Optional.empty();
        }
        String name = entry.getName();
        if (name.startsWith("/") || name.indexOf('\0') >= 0) {
            return Optional.empty();
        }
        List<String> segments = segments(name);
        if (segments.contains("..") || segments.size() < 2 + documentationPath.size()) {
            return Optional.empty();
        }
        List<String> inRepository = segments.subList(1, segments.size());
        if (!inRepository.subList(0, documentationPath.size()).equals(documentationPath)) {
            return Optional.empty();
        }
        List<String> relative = inRepository.subList(documentationPath.size(), inRepository.size());
        String fileName = relative.getLast().toLowerCase(Locale.ROOT);
        if (fileExtensions.stream().noneMatch(fileName::endsWith)) {
            return Optional.empty();
        }
        return Optional.of(Path.of(String.join("/", relative)));
    }

    private static long write(InputStream content, Path file, long allowance) throws IOException {
        byte[] buffer = new byte[8192];
        long written = 0;
        try (OutputStream out = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW)) {
            int read;
            while ((read = content.read(buffer)) != -1) {
                written += read;
                if (written > allowance) {
                    throw new ArchiveRejectedException("the documentation is larger than max-copy-size");
                }
                out.write(buffer, 0, read);
            }
        }
        return written;
    }

    /** Counts what the archive unpacks to, and refuses more than the limits allow. */
    private static final class Unpacked extends FilterInputStream {
        private final long maxBytes;
        private long bytes;
        private long headersStart = -1;

        Unpacked(InputStream in, long maxBytes) {
            super(in);
            this.maxBytes = maxBytes;
        }

        void startHeaders() {
            headersStart = bytes;
        }

        void endHeaders() {
            headersStart = -1;
        }

        @Override
        public int read() throws IOException {
            int read = super.read();
            if (read != -1) {
                count(1);
            }
            return read;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int read = super.read(buffer, offset, length);
            if (read > 0) {
                count(read);
            }
            return read;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = super.skip(n);
            if (skipped > 0) {
                count(skipped);
            }
            return skipped;
        }

        private void count(long read) {
            bytes += read;
            if (bytes > maxBytes) {
                throw new ArchiveRejectedException(
                        "the repository archive unpacks to more than " + maxBytes + " bytes");
            }
            if (headersStart >= 0 && bytes - headersStart > MAX_HEADER_BYTES) {
                throw new ArchiveRejectedException(
                        "an archive entry's headers are larger than " + MAX_HEADER_BYTES + " bytes");
            }
        }
    }

    private static List<String> segments(String path) {
        return Arrays.stream(path.split("/"))
                .filter(segment -> !segment.isEmpty() && !segment.equals("."))
                .toList();
    }
}
