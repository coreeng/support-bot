package com.coreeng.supportbot.docanalysis.contextmode;

import com.coreeng.supportbot.config.ConditionalOnLlmEnabled;
import com.coreeng.supportbot.config.ContextModeType;
import com.coreeng.supportbot.docanalysis.DocumentationPage;
import com.coreeng.supportbot.docanalysis.OpenResult;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * The pages a keyword search ranks highest for each thread, as many as fit, so only those have to
 * fit in one call. No model call chooses them.
 */
@Component
@ConditionalOnLlmEnabled
@ConditionalOnProperty(name = "documentation-analysis.enabled", havingValue = "true")
@ConditionalOnProperty(name = "documentation-analysis.context-mode", havingValue = "bm25")
final class Bm25ContextMode implements ContextMode {

    @Override
    public String label() {
        return ContextModeType.BM25.configValue();
    }

    @Override
    public String fingerprint() {
        return Bm25DocumentationSession.RANKING;
    }

    @Override
    public OpenResult open(List<DocumentationPage> pages, String version, int maxInputTokens) {
        return new OpenResult.Opened(Bm25DocumentationSession.of(version, pages));
    }
}
