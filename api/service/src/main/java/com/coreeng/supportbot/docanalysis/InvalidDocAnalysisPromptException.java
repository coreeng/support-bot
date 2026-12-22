package com.coreeng.supportbot.docanalysis;

/** Prompt text that cannot be put in use; the message is shown to whoever tried to save it. */
public class InvalidDocAnalysisPromptException extends RuntimeException {
    public InvalidDocAnalysisPromptException(String message) {
        super(message);
    }
}
