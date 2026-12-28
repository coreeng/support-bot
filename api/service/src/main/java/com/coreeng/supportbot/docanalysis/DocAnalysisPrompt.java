package com.coreeng.supportbot.docanalysis;

import com.coreeng.supportbot.analysis.AnalysisPrompt;
import com.coreeng.supportbot.analysis.AnalysisPromptType;
import org.jspecify.annotations.Nullable;

/**
 * A prompt the documentation analysis sends.
 *
 * @param inUse null when no version is in use, which stops the analysis until one is saved
 */
public record DocAnalysisPrompt(
        AnalysisPromptType type, @Nullable AnalysisPrompt inUse) {

    /** Names the prompt to the page: the value stored in {@code analysis_prompt.type}. */
    public String key() {
        return type.dbValue();
    }
}
