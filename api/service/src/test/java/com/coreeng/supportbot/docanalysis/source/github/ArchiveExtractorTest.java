package com.coreeng.supportbot.docanalysis.source.github;

import static com.coreeng.supportbot.docanalysis.source.github.TarGz.TOP;
import static com.coreeng.supportbot.docanalysis.source.github.TarGz.archive;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ArchiveExtractorTest {

    @TempDir
    Path temp;

    @Test
    void keepsOnlyFilesUnderThePathWithAConfiguredExtension() throws IOException {
        byte[] tarGz = archive()
                .file("README.md", "readme")
                .file("docs/index.md", "index")
                .file("docs/billing/invoices.MDX", "invoices")
                .file("docs/billing/diagram.png", "png")
                .file("docsite/other.md", "other")
                .file("src/docs/nested.md", "nested")
                .build();

        int kept = extract(new ArchiveExtractor("docs", List.of(".md", ".mdx"), 1_000, 10), tarGz);

        assertThat(kept).isEqualTo(2);
        assertThat(filesIn(copy())).containsExactlyInAnyOrder("index.md", "billing/invoices.MDX");
        assertThat(copy().resolve("index.md")).hasContent("index");
    }

    @Test
    void keepsTheWholeRepositoryWhenThePathIsTheRoot() throws IOException {
        byte[] tarGz = archive()
                .file("README.md", "readme")
                .file("guides/start.md", "start")
                .build();

        extract(new ArchiveExtractor("", List.of(".md"), 1_000, 10), tarGz);

        assertThat(filesIn(copy())).containsExactlyInAnyOrder("README.md", "guides/start.md");
    }

    @Test
    void skipsASymbolicLink() throws IOException {
        byte[] tarGz = archive()
                .file("docs/index.md", "index")
                .symbolicLink("docs/passwd.md", "/etc/passwd")
                .symbolicLink("docs/up.md", "../../outside.md")
                .build();

        extract(extractor(), tarGz);

        assertThat(filesIn(copy())).containsExactly("index.md");
        assertThat(filesIn(temp)).containsExactly("copy/index.md");
    }

    @Test
    void skipsAHardLink() throws IOException {
        byte[] tarGz = archive()
                .file("docs/index.md", "index")
                .hardLink("docs/linked.md", TOP + "docs/index.md")
                .hardLink("docs/passwd.md", "/etc/passwd")
                .build();

        extract(extractor(), tarGz);

        assertThat(filesIn(copy())).containsExactly("index.md");
    }

    @Test
    void skipsAPathContainingDotDot() throws IOException {
        byte[] tarGz = archive()
                .file("docs/index.md", "index")
                .file("docs/../../escaped.md", "escaped")
                .file("docs/area/../../../../escaped.md", "escaped")
                .build();

        extract(extractor(), tarGz);

        assertThat(filesIn(copy())).containsExactly("index.md");
        assertThat(filesIn(temp)).containsExactly("copy/index.md");
    }

    @Test
    void skipsAnAbsolutePath() throws IOException {
        byte[] tarGz = archive()
                .file("docs/index.md", "index")
                .rawFile("/" + TOP + "docs/absolute.md", "absolute")
                .build();

        extract(extractor(), tarGz);

        assertThat(filesIn(copy())).containsExactly("index.md");
    }

    @Test
    void failsWhenTheKeptFilesExceedTheSizeLimit() {
        byte[] tarGz = archive().file("docs/a.md", 600).file("docs/b.md", 600).build();
        ArchiveExtractor extractor = new ArchiveExtractor("docs", List.of(".md"), 1_000, 10);

        assertThatThrownBy(() -> extract(extractor, tarGz))
                .isInstanceOf(ArchiveRejectedException.class)
                .hasMessageContaining("max-copy-size");
    }

    @Test
    void countsOnlyTheKeptFilesAgainstTheLimits() throws IOException {
        byte[] tarGz = archive()
                .file("assets/video.mp4", 5_000)
                .file("assets/a.md", "a")
                .file("assets/b.md", "b")
                .file("docs/index.md", "index")
                .build();

        int kept = extract(new ArchiveExtractor("docs", List.of(".md"), 1_000, 1), tarGz);

        assertThat(kept).isEqualTo(1);
    }

    @Test
    void failsWhenTheKeptFilesExceedTheFileLimit() {
        byte[] tarGz = archive()
                .file("docs/a.md", "a")
                .file("docs/b.md", "b")
                .file("docs/c.md", "c")
                .build();
        ArchiveExtractor extractor = new ArchiveExtractor("docs", List.of(".md"), 1_000, 2);

        assertThatThrownBy(() -> extract(extractor, tarGz))
                .isInstanceOf(ArchiveRejectedException.class)
                .hasMessageContaining("max-files");
    }

    @Test
    void failsWhenTheArchiveUnpacksToMoreThanTheLimitEvenInFilesItLeavesOut() {
        byte[] tarGz = archive()
                .file("docs/index.md", "index")
                .file("assets/video.mp4", 20_000)
                .build();
        ArchiveExtractor extractor = new ArchiveExtractor("docs", List.of(".md"), 1_000, 10, 10_000);

        assertThatThrownBy(() -> extract(extractor, tarGz))
                .isInstanceOf(ArchiveRejectedException.class)
                .hasMessageContaining("unpacks to more than 10000 bytes");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void failsOnAnEntryWhoseHeadersAreLargerThanTheLimit(boolean gnuLongName) {
        String name = TOP + "docs/" + "a".repeat((int) ArchiveExtractor.MAX_HEADER_BYTES) + ".md";
        TarGz crafted = archive().file("docs/index.md", "index");
        if (gnuLongName) {
            crafted.header(TarConstants.LF_GNUTYPE_LONGNAME, name + "\0");
        } else {
            crafted.header(TarConstants.LF_PAX_EXTENDED_HEADER_LC, paxRecord("path", name));
        }
        byte[] tarGz = crafted.rawFile("short.md", "long").build();

        assertThatThrownBy(() -> extract(extractor(), tarGz))
                .isInstanceOf(ArchiveRejectedException.class)
                .hasMessageContaining("headers are larger than");
    }

    @Test
    void failsOnASparseEntryEvenOutsideThePath() {
        // Its gap is made up by the tar reader rather than read, so it would get past the count of
        // what the archive unpacks to: here twice the limit.
        byte[] tarGz = archive()
                .file("docs/index.md", "index")
                .header(
                        TarConstants.LF_PAX_EXTENDED_HEADER_LC,
                        paxRecord("GNU.sparse.major", "1")
                                + paxRecord("GNU.sparse.minor", "0")
                                + paxRecord("GNU.sparse.name", TOP + "assets/hole.bin")
                                + paxRecord("GNU.sparse.realsize", "20000"))
                // A sparse map of one 20000-byte gap and no data, padded to a block.
                .file("assets/hole.bin", "1\n20000\n0\n" + "\0".repeat(502))
                .build();
        ArchiveExtractor extractor = new ArchiveExtractor("docs", List.of(".md"), 1_000, 10, 10_000);

        assertThatThrownBy(() -> extract(extractor, tarGz))
                .isInstanceOf(ArchiveRejectedException.class)
                .hasMessageContaining("sparse entry");
    }

    @Test
    void keepsAFileWithALongPathAfterLargeFilesItLeavesOut() throws IOException {
        String deep = String.join("/", Collections.nCopies(4, "a".repeat(60))) + "/page.md";
        byte[] tarGz = archive()
                .file("assets/video.mp4", 3 * (int) ArchiveExtractor.MAX_HEADER_BYTES)
                .file("docs/" + deep, "deep")
                .build();

        extract(extractor(), tarGz);

        assertThat(filesIn(copy())).containsExactly(deep);
    }

    @Test
    void failsOnAnArchiveThatIsNotGzippedTar() {
        assertThatThrownBy(() -> extract(extractor(), "not an archive".getBytes(UTF_8)))
                .isInstanceOf(IOException.class);
    }

    /** A POSIX extended header record: its own length in decimal, then {@code key=value}. */
    private static String paxRecord(String key, String value) {
        String body = " " + key + "=" + value + "\n";
        int length = body.length() + 1;
        while (String.valueOf(length).length() + body.length() != length) {
            length++;
        }
        return length + body;
    }

    private static ArchiveExtractor extractor() {
        return new ArchiveExtractor("docs", List.of(".md"), 1_000, 10);
    }

    private int extract(ArchiveExtractor extractor, byte[] tarGz) throws IOException {
        Files.createDirectories(copy());
        return extractor.extract(new ByteArrayInputStream(tarGz), copy());
    }

    private Path copy() {
        return temp.resolve("copy");
    }

    static List<String> filesIn(Path directory) throws IOException {
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(file -> !Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS))
                    .map(file -> directory.relativize(file).toString())
                    .toList();
        }
    }
}
