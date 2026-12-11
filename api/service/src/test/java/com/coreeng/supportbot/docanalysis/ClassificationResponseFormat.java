package com.coreeng.supportbot.docanalysis;

import dev.langchain4j.model.chat.request.ResponseFormat;

/** Gives tests outside this package the response format the classification call asks for. */
public final class ClassificationResponseFormat {

    private ClassificationResponseFormat() {}

    public static ResponseFormat get() {
        return ClassificationAnswer.RESPONSE_FORMAT;
    }
}
