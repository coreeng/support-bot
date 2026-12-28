package com.coreeng.supportbot.docanalysis.rest;

import com.coreeng.supportbot.analysis.AnalysisPrompt;
import com.coreeng.supportbot.config.ConditionalOnLlmEnabled;
import com.coreeng.supportbot.docanalysis.DocAnalysisPrompt;
import com.coreeng.supportbot.docanalysis.DocAnalysisPromptService;
import com.coreeng.supportbot.docanalysis.InvalidDocAnalysisPromptException;
import com.coreeng.supportbot.docanalysis.rest.DocAnalysisPromptsUI.PromptUI;
import com.coreeng.supportbot.docanalysis.rest.DocAnalysisPromptsUI.SaveRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Documentation Analysis page's prompts, open to the page's roles. A save makes every result
 * stale, so the next request for a window classifies its tickets again. {@code max-tickets-per-day}
 * does not limit that: it counts tickets, and one classified again within the day counts once. What
 * limits it is {@code max-prompt-saves-per-day}, the saves of one prompt in any 24 hours.
 */
@RestController
@RequestMapping("/documentation-analysis/prompts")
@ConditionalOnLlmEnabled
@ConditionalOnProperty(name = "documentation-analysis.enabled", havingValue = "true")
@RequiredArgsConstructor
public class DocAnalysisPromptController {

    private final DocAnalysisPromptService promptService;

    @GetMapping
    public DocAnalysisPromptsUI getPrompts() {
        return new DocAnalysisPromptsUI(
                promptService.prompts().stream()
                        .map(DocAnalysisPromptController::toUI)
                        .toList(),
                DocAnalysisPromptService.MAX_CHARACTERS,
                promptService.maxSavesPerDay());
    }

    @PutMapping("/{key}")
    public PromptUI savePrompt(@PathVariable String key, @RequestBody SaveRequest request) {
        if (request.content() == null) {
            throw new InvalidDocAnalysisPromptException("The prompt must not be empty.");
        }
        return toUI(promptService.save(key, request.version(), request.content()));
    }

    private static PromptUI toUI(DocAnalysisPrompt prompt) {
        AnalysisPrompt inUse = prompt.inUse();
        return inUse == null
                ? new PromptUI(prompt.key(), null, "")
                : new PromptUI(prompt.key(), inUse.version(), inUse.content());
    }
}
