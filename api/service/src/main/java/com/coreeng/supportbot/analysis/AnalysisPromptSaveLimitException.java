package com.coreeng.supportbot.analysis;

import java.time.Instant;
import lombok.Getter;

/** The prompt type already has as many recent versions as its {@link AnalysisPromptSaveLimit} allows. */
@Getter
public class AnalysisPromptSaveLimitException extends RuntimeException {

    /** When the version was created that has to pass out of the limit's time before a save fits. */
    private final Instant blockingVersionCreatedAt;

    public AnalysisPromptSaveLimitException(AnalysisPromptType type, Instant blockingVersionCreatedAt) {
        super("The " + type.dbValue() + " prompt has reached its save limit");
        this.blockingVersionCreatedAt = blockingVersionCreatedAt;
    }
}
