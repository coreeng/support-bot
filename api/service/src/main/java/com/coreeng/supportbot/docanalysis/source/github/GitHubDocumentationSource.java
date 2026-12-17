package com.coreeng.supportbot.docanalysis.source.github;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.coreeng.supportbot.analysis.AnalysisPromptType;
import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import com.coreeng.supportbot.config.DocumentationSourceType;
import com.coreeng.supportbot.docanalysis.DocumentationPage;
import com.coreeng.supportbot.docanalysis.DocumentationSource;
import com.coreeng.supportbot.docanalysis.Fingerprint;
import com.coreeng.supportbot.docanalysis.OpenResult;
import com.coreeng.supportbot.docanalysis.SourceStatus;
import com.coreeng.supportbot.docanalysis.contextmode.ContextMode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;

/** Reads the pages from the copy of the documentation repository and hands them to the context mode. */
@Slf4j
final class GitHubDocumentationSource implements DocumentationSource {

    static final String NO_COPY = "The documentation could not be fetched from GitHub, and no earlier copy is held.";
    static final String UNREADABLE_COPY = "The copy of the documentation could not be read.";
    static final String NO_PAGES =
            "The documentation holds no pages: no file under the configured path has a configured extension.";
    static final String EVERY_FILE_LEFT_OUT = "The documentation holds no pages: every file under the configured path"
            + " that has a configured extension was left out because of its name. A file is left out when its path"
            + " holds a quote, an angle bracket or a control character, or when its directory directly under the"
            + " configured path has a blank name.";

    private final Object copyLock = new Object();
    private final DocumentationCopy copy;
    private final DocumentationAnalysisProps.GitHub settings;
    private final ContextMode mode;
    private final int targetInputTokens;

    GitHubDocumentationSource(
            DocumentationCopy copy,
            DocumentationAnalysisProps.GitHub settings,
            ContextMode mode,
            int targetInputTokens) {
        this.copy = copy;
        this.settings = settings;
        this.mode = mode;
        this.targetInputTokens = targetInputTokens;
    }

    @Override
    public OpenResult open() {
        HeldCopy held;
        PagesRead read;
        // The next refresh that fetches a newer commit deletes the directory this one returned, so
        // the read has to finish before another refresh starts.
        synchronized (copyLock) {
            Optional<HeldCopy> refreshed = copy.refresh();
            if (refreshed.isEmpty()) {
                return new OpenResult.Unavailable(NO_COPY);
            }
            held = refreshed.get();
            try {
                read = readPages(held.directory());
            } catch (IOException | UncheckedIOException e) {
                log.atWarn().setCause(e).log("Could not read the documentation copy of commit {}", held.commit());
                return new OpenResult.Unavailable(UNREADABLE_COPY);
            }
        }
        if (read.pages().isEmpty()) {
            return new OpenResult.Unavailable(read.leftOut() > 0 ? EVERY_FILE_LEFT_OUT : NO_PAGES);
        }
        return mode.open(read.pages(), held.commit(), targetInputTokens);
    }

    @Override
    public Optional<SourceStatus> status() {
        return copy.current().map(held -> new SourceStatus(held.commit(), held.fetchedAt()));
    }

    @Override
    public String fingerprint() {
        List<String> parts = new ArrayList<>(List.of(
                DocumentationSourceType.GITHUB.configValue(),
                mode.label(),
                mode.fingerprint(),
                settings.repository(),
                settings.branch(),
                settings.path()));
        // Extensions match whatever their case and order, so neither changes which files are pages.
        parts.addAll(settings.fileExtensions().stream()
                .map(extension -> extension.toLowerCase(Locale.ROOT))
                .distinct()
                .sorted()
                .toList());
        return Fingerprint.of(parts);
    }

    @Override
    public List<AnalysisPromptType> prompts() {
        return mode.prompts();
    }

    @Override
    public String mode() {
        return mode.label();
    }

    private static PagesRead readPages(Path directory) throws IOException {
        List<String> ids;
        try (Stream<Path> files = Files.walk(directory)) {
            ids = files.filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    .map(file -> directory.relativize(file).toString())
                    .sorted()
                    .toList();
        }
        List<DocumentationPage> pages = new ArrayList<>();
        int leftOut = 0;
        for (String id : ids) {
            int slash = id.indexOf('/');
            String area = slash < 0 ? null : id.substring(0, slash);
            if (!DocumentationPage.isValidId(id) || (area != null && area.isBlank())) {
                leftOut++;
                continue;
            }
            // Decoded leniently: one file that is not valid UTF-8 should not make the source unavailable.
            String text = new String(Files.readAllBytes(directory.resolve(id)), UTF_8);
            pages.add(new DocumentationPage(id, area, text));
        }
        if (leftOut > 0) {
            log.atWarn()
                    .log(
                            "Left out {} documentation files whose paths hold a quote, angle bracket or control"
                                    + " character, or whose directory directly under the configured path has a"
                                    + " blank name",
                            leftOut);
        }
        return new PagesRead(pages, leftOut);
    }

    /** @param leftOut the files that are not among {@code pages} because of their names */
    private record PagesRead(List<DocumentationPage> pages, int leftOut) {}
}
