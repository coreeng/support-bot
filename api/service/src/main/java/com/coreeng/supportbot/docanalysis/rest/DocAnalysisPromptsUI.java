package com.coreeng.supportbot.docanalysis.rest;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The prompts the page's Prompts dialog shows and saves.
 *
 * @param prompts the prompts the analysis sends as configured, the classification prompt first
 * @param maxCharacters the longest text a save accepts
 * @param maxSavesPerDay the saves of one prompt accepted in any 24 hours
 */
public record DocAnalysisPromptsUI(List<PromptUI> prompts, int maxCharacters, int maxSavesPerDay) {

    /**
     * @param key names the prompt in the save request's path
     * @param version the version in use, sent back with a save; absent when none is in use
     * @param content the text in use; empty when none is
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PromptUI(String key, @Nullable Integer version, String content) {}

    /**
     * @param version the {@link PromptUI#version()} the text was written against, absent when there was none
     * @param content the new text
     */
    public record SaveRequest(
            @Nullable Integer version, @Nullable String content) {}
}
