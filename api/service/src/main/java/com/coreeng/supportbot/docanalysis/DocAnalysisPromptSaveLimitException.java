package com.coreeng.supportbot.docanalysis;

import java.time.Instant;
import lombok.Getter;

/** The prompt has been saved as often as {@code documentation-analysis.max-prompt-saves-per-day} allows. */
@Getter
public class DocAnalysisPromptSaveLimitException extends RuntimeException {

    private final int maxSavesPerDay;
    private final Instant nextSaveAt;

    public DocAnalysisPromptSaveLimitException(int maxSavesPerDay, Instant nextSaveAt) {
        super("The prompt already has " + maxSavesPerDay + " versions from the last 24 hours; the next can be saved at "
                + nextSaveAt);
        this.maxSavesPerDay = maxSavesPerDay;
        this.nextSaveAt = nextSaveAt;
    }
}
