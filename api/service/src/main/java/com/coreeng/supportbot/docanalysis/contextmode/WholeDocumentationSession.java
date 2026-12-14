package com.coreeng.supportbot.docanalysis.contextmode;

import com.coreeng.supportbot.docanalysis.ContextAnswer;
import com.coreeng.supportbot.docanalysis.DocumentationSession;

/** Gives every thread the same answer: every page, read once when the session opened. */
final class WholeDocumentationSession implements DocumentationSession {

    private final String version;
    private final ContextAnswer.Pages whole;
    private final int estimatedTokens;

    WholeDocumentationSession(String version, ContextAnswer.Pages whole) {
        this.version = version;
        this.whole = whole;
        this.estimatedTokens = whole.estimatedTokens();
    }

    @Override
    public String version() {
        return version;
    }

    @Override
    public ContextAnswer findContext(String thread, int budget) {
        if (estimatedTokens > budget) {
            // Retryable: a later commit can shrink the documentation without changing the prompt ID.
            return new ContextAnswer.Failed(ContextAnswer.Failed.CONTEXT_TOO_LARGE, true);
        }
        return whole;
    }
}
