package com.coreeng.supportbot.analysis;

/** The version in use is not the one the new text was written against. */
public class AnalysisPromptConflictException extends RuntimeException {
    public AnalysisPromptConflictException(String message) {
        super(message);
    }
}
