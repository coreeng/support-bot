package com.coreeng.supportbot.config;

import static java.util.stream.Collectors.joining;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Settings of the documentation analysis: the analysis's own and the context mode at the top, each
 * source's under {@link Source}. While {@link #enabled()} is false the values are not checked, so
 * settings the feature does not use cannot block startup; a value that cannot be read as its type
 * at all still fails binding. The feature also needs an LLM provider.
 */
@ConfigurationProperties(prefix = DocumentationAnalysisProps.PREFIX)
public record DocumentationAnalysisProps(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("150000") int targetInputTokens,
        @DefaultValue("500") int maxTicketsPerDay,
        @DefaultValue("5") int maxPromptSavesPerDay,
        @DefaultValue("24h") Duration failureRetryDelay,
        @DefaultValue("3") int maxAttempts,
        @DefaultValue("15m") Duration runRetryDelay,
        @DefaultValue("5m") Duration callTimeout,
        @DefaultValue("whole") String contextMode,
        @DefaultValue Source source) {

    static final String PREFIX = "documentation-analysis";

    public DocumentationAnalysisProps {
        if (enabled) {
            requirePositive(targetInputTokens, "target-input-tokens");
            requirePositive(maxTicketsPerDay, "max-tickets-per-day");
            requirePositive(maxPromptSavesPerDay, "max-prompt-saves-per-day");
            requirePositive(failureRetryDelay, "failure-retry-delay");
            requirePositive(maxAttempts, "max-attempts");
            requirePositive(runRetryDelay, "run-retry-delay");
            requirePositive(callTimeout, "call-timeout");
            source.validate();
            ContextModeType.parse(contextMode);
        }
    }

    /** The context mode selected by {@code context-mode}. Fails when it names no known mode. */
    public ContextModeType selectedContextMode() {
        return ContextModeType.parse(contextMode);
    }

    public record Source(
            @DefaultValue("github") String type,
            @DefaultValue GitHub github) {

        /** The source selected by {@code type}. Fails when it names no known source. */
        public DocumentationSourceType selectedType() {
            return DocumentationSourceType.parse(type);
        }

        void validate() {
            switch (selectedType()) {
                case GITHUB -> github.validate();
            }
        }
    }

    public record GitHub(
            @DefaultValue("") String repository,
            @DefaultValue("main") String branch,
            @DefaultValue("docs") String path,
            @DefaultValue({".md", ".mdx"}) List<String> fileExtensions,
            @DefaultValue("/tmp/documentation-analysis") String copyLocation,
            @DefaultValue("24h") Duration maxCopyAge,
            @DefaultValue("50MB") DataSize maxCopySize,
            @DefaultValue("5000") int maxFiles) {

        private static final String GITHUB_PREFIX = PREFIX + ".source.github.";
        private static final String WHEN_SELECTED = " when " + DocumentationSourceType.PROPERTY + "=github";
        // The owner starts with a letter or digit; the name is not made of dots alone, so not . or ..
        // The Helm schema holds the same pattern.
        private static final Pattern REPOSITORY =
                Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]*/[A-Za-z0-9._-]*[A-Za-z0-9_-][A-Za-z0-9._-]*");

        public GitHub {
            repository = repository.trim();
            branch = branch.trim();
            path = normalisePath(path);
            fileExtensions = fileExtensions.stream().map(String::trim).toList();
            copyLocation = copyLocation.trim();
        }

        /**
         * Drops empty and {@code .} segments, so the repository root is always {@code ""}. A leading
         * slash and {@code ..} segments are kept for {@link #validate()} to refuse.
         */
        private static String normalisePath(String path) {
            String trimmed = path.trim();
            String relative = Arrays.stream(trimmed.split("/"))
                    .filter(segment -> !segment.isEmpty() && !segment.equals("."))
                    .collect(joining("/"));
            return trimmed.startsWith("/") ? "/" + relative : relative;
        }

        void validate() {
            if (repository.isEmpty()) {
                throw new IllegalArgumentException(GITHUB_PREFIX + "repository is required" + WHEN_SELECTED);
            }
            if (!REPOSITORY.matcher(repository).matches()) {
                throw new IllegalArgumentException(GITHUB_PREFIX
                        + "repository must be in owner/name format, using letters, digits, '-', '_' and '.', got: "
                        + repository);
            }
            if (branch.isEmpty()) {
                throw new IllegalArgumentException(GITHUB_PREFIX + "branch is required" + WHEN_SELECTED);
            }
            if (branch.startsWith("-")
                    || branch.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
                throw new IllegalArgumentException(GITHUB_PREFIX
                        + "branch must not start with '-' or contain whitespace or control characters, got: " + branch);
            }
            // Git refuses both in branch names too. A '.' or '..' segment would otherwise move the
            // GitHub API address the branch is looked up at.
            if (branch.contains("..") || Arrays.stream(branch.split("/", -1)).anyMatch(part -> part.startsWith("."))) {
                throw new IllegalArgumentException(
                        GITHUB_PREFIX + "branch must not contain '..' or a part starting with '.', got: " + branch);
            }
            if (path.startsWith("/") || Arrays.asList(path.split("/")).contains("..")) {
                throw new IllegalArgumentException(
                        GITHUB_PREFIX + "path must be relative to the repository root, without '..', got: " + path);
            }
            if (fileExtensions.isEmpty()) {
                throw new IllegalArgumentException(GITHUB_PREFIX + "file-extensions must not be empty");
            }
            for (String extension : fileExtensions) {
                if (extension.length() < 2 || !extension.startsWith(".")) {
                    throw new IllegalArgumentException(
                            GITHUB_PREFIX + "file-extensions must each start with '.' and name an extension, got: '"
                                    + extension + "'");
                }
            }
            Path copy = Path.of(copyLocation).normalize();
            if (!copy.isAbsolute() || copy.getNameCount() == 0) {
                throw new IllegalArgumentException(GITHUB_PREFIX
                        + "copy-location must be an absolute path other than the filesystem root, got: "
                        + copyLocation);
            }
            requirePositive(maxCopyAge, "source.github.max-copy-age");
            if (maxCopySize.toBytes() <= 0) {
                throw new IllegalArgumentException(GITHUB_PREFIX + "max-copy-size must be positive");
            }
            requirePositive(maxFiles, "source.github.max-files");
        }
    }

    private static void requirePositive(int value, String setting) {
        if (value <= 0) {
            throw new IllegalArgumentException(PREFIX + "." + setting + " must be positive");
        }
    }

    private static void requirePositive(Duration value, String setting) {
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(PREFIX + "." + setting + " must be positive");
        }
    }
}
