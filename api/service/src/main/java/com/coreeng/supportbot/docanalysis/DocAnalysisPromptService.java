package com.coreeng.supportbot.docanalysis;

import com.coreeng.supportbot.analysis.AnalysisPrompt;
import com.coreeng.supportbot.analysis.AnalysisPromptConflictException;
import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.analysis.AnalysisPromptSaveLimit;
import com.coreeng.supportbot.analysis.AnalysisPromptSaveLimitException;
import com.coreeng.supportbot.analysis.AnalysisPromptType;
import com.coreeng.supportbot.analysis.AnalysisService;
import com.coreeng.supportbot.config.ConditionalOnLlmEnabled;
import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Shows and replaces the prompts the documentation analysis sends as it is configured: the
 * classification prompt, then whatever the source and its context mode send.
 *
 * <p>Each prompt's text is part of {@code doc_analysis.prompt_id}, so a save makes every result
 * stale, and the next request for a window starts classifying its tickets again. {@code
 * documentation-analysis.max-tickets-per-day} does not limit that, as a ticket classified again
 * within the day counts once, so {@code max-prompt-saves-per-day} limits the saves instead.
 */
@Service
@ConditionalOnLlmEnabled
@ConditionalOnProperty(name = "documentation-analysis.enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class DocAnalysisPromptService {

    /**
     * About 5,000 tokens, over twice the longest seeded prompt. A prompt counts against {@code
     * documentation-analysis.target-input-tokens} for every ticket, and one that leaves a thread no
     * room fails them all.
     */
    public static final int MAX_CHARACTERS = 20_000;

    private static final Duration DAY = Duration.ofHours(24);

    private final AnalysisService analysisService;
    private final DocumentationSource source;
    private final DocumentationAnalysisProps props;
    private final Clock clock;

    /** The versions of one prompt that may be saved in any 24 hours. */
    public int maxSavesPerDay() {
        return props.maxPromptSavesPerDay();
    }

    /** @throws AnalysisPromptLoadException when the prompt store could not be read */
    public List<DocAnalysisPrompt> prompts() {
        return types().stream()
                .map(type -> new DocAnalysisPrompt(type, analysisService.inUsePrompt(type)))
                .toList();
    }

    /**
     * Puts the text in use as the prompt's next version. Text equal to the version in use changes
     * nothing.
     *
     * @param key the {@link DocAnalysisPrompt#key()} of one of {@link #prompts()}
     * @param expectedVersion the version in use when the text was written, or null when none was
     * @throws UnknownDocAnalysisPromptException when the analysis sends no prompt with that key
     * @throws InvalidDocAnalysisPromptException when the text is blank, holds a null character or is longer than
     *     {@link #MAX_CHARACTERS}
     * @throws AnalysisPromptConflictException when another version has been put in use since
     * @throws DocAnalysisPromptSaveLimitException when the prompt already has {@link #maxSavesPerDay()}
     *     versions from the last 24 hours
     */
    public DocAnalysisPrompt save(String key, @Nullable Integer expectedVersion, String content) {
        AnalysisPromptType type = types().stream()
                .filter(candidate -> candidate.dbValue().equals(key))
                .findFirst()
                .orElseThrow(() -> new UnknownDocAnalysisPromptException(key));
        if (content.isBlank()) {
            throw new InvalidDocAnalysisPromptException("The prompt must not be empty.");
        }
        if (content.indexOf('\u0000') >= 0) {
            // PostgreSQL text cannot hold it, so the save would fail in the database.
            throw new InvalidDocAnalysisPromptException("The prompt must not contain a null character.");
        }
        if (content.length() > MAX_CHARACTERS) {
            throw new InvalidDocAnalysisPromptException("The prompt is " + content.length()
                    + " characters long; it must not be longer than " + MAX_CHARACTERS + ".");
        }
        AnalysisPrompt saved;
        try {
            saved = analysisService.replaceInUsePrompt(
                    type,
                    expectedVersion,
                    content,
                    new AnalysisPromptSaveLimit(
                            maxSavesPerDay(), clock.instant().minus(DAY)));
        } catch (AnalysisPromptSaveLimitException e) {
            throw new DocAnalysisPromptSaveLimitException(
                    maxSavesPerDay(), e.blockingVersionCreatedAt().plus(DAY));
        }
        if (!Integer.valueOf(saved.version()).equals(expectedVersion)) {
            log.info(
                    "Documentation analysis prompt {} is now version {}: results under the previous one are stale",
                    key,
                    saved.version());
        }
        return new DocAnalysisPrompt(type, saved);
    }

    private List<AnalysisPromptType> types() {
        return Stream.concat(Stream.of(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION), source.prompts().stream())
                .distinct()
                .toList();
    }
}
