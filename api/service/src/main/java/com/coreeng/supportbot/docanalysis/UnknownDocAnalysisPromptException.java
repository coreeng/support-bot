package com.coreeng.supportbot.docanalysis;

/** No prompt the analysis sends, as configured, has this key. */
public class UnknownDocAnalysisPromptException extends RuntimeException {
    public UnknownDocAnalysisPromptException(String key) {
        super("The documentation analysis sends no prompt named '" + key + "'");
    }
}
