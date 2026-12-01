package com.coreeng.supportbot.docanalysis.contextmode;

import com.coreeng.supportbot.config.ConditionalOnLlmEnabled;
import com.coreeng.supportbot.config.ContextModeType;
import com.coreeng.supportbot.docanalysis.ContextAnswer;
import com.coreeng.supportbot.docanalysis.DocumentationPage;
import com.coreeng.supportbot.docanalysis.OpenResult;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Every page for every thread, so the documentation as a whole has to fit in one call. */
@Component
@ConditionalOnLlmEnabled
@ConditionalOnProperty(name = "documentation-analysis.enabled", havingValue = "true")
@ConditionalOnProperty(name = "documentation-analysis.context-mode", havingValue = "whole", matchIfMissing = true)
final class WholeContextMode implements ContextMode {

    /**
     * Tokens of {@code target-input-tokens} kept for the thread and the classification prompt. Each
     * ticket's budget is the limit less those two, so documentation that only just fits the limit
     * would open and then fail every ticket.
     */
    static final int THREAD_AND_PROMPT_RESERVE = 10_000;

    @Override
    public String label() {
        return ContextModeType.WHOLE.configValue();
    }

    @Override
    public String fingerprint() {
        return "";
    }

    @Override
    public OpenResult open(List<DocumentationPage> pages, String version, int targetInputTokens) {
        ContextAnswer.Pages whole = new ContextAnswer.Pages(
                pages,
                pages.stream()
                        .map(DocumentationPage::area)
                        .filter(Objects::nonNull)
                        .distinct()
                        .sorted()
                        .toList(),
                List.of(),
                List.of(),
                null);
        int tokens = whole.estimatedTokens();
        if (tokens > targetInputTokens - THREAD_AND_PROMPT_RESERVE) {
            return new OpenResult.Unavailable("The documentation is estimated at " + tokens
                    + " tokens, more than documentation-analysis.target-input-tokens (" + targetInputTokens
                    + ") less the "
                    + THREAD_AND_PROMPT_RESERVE + " tokens kept for the thread and the prompt."
                    + " With documentation-analysis.context-mode set to " + label()
                    + ", every page is sent with every ticket, so the documentation has to fit within that.");
        }
        return new OpenResult.Opened(new WholeDocumentationSession(version, whole));
    }
}
