package com.coreeng.supportbot.docanalysis.contextmode;

import com.coreeng.supportbot.analysis.AnalysisPrompt;
import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.analysis.AnalysisPromptType;
import com.coreeng.supportbot.analysis.AnalysisService;
import com.coreeng.supportbot.config.ConditionalOnLlmEnabled;
import com.coreeng.supportbot.config.ContextModeType;
import com.coreeng.supportbot.docanalysis.DocAnalysisUsage;
import com.coreeng.supportbot.docanalysis.DocClassificationModel;
import com.coreeng.supportbot.docanalysis.DocumentationPage;
import com.coreeng.supportbot.docanalysis.Fingerprint;
import com.coreeng.supportbot.docanalysis.OpenResult;
import com.coreeng.supportbot.docanalysis.TokenEstimator;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * The pages of the areas a model call chooses for each thread, with the pages that belong to no
 * area, so only those have to fit in one call.
 */
@Component
@ConditionalOnLlmEnabled
@ConditionalOnProperty(name = "documentation-analysis.enabled", havingValue = "true")
@ConditionalOnProperty(name = "documentation-analysis.context-mode", havingValue = "routed")
@EnableConfigurationProperties(RoutedContextModeProps.class)
@Slf4j
final class RoutedContextMode implements ContextMode {

    static final String NO_AREAS = "The documentation has no areas: no page belongs to one. With"
            + " documentation-analysis.context-mode set to routed, pages are chosen by area, so the documentation"
            + " has to be arranged in areas.";
    private static final String MAX_AREAS_PLACEHOLDER = "{{max_areas}}";

    private final DocClassificationModel model;
    private final AnalysisService analysisService;
    private final DocAnalysisUsage usage;
    private final int maxAreas;

    /**
     * @param model the client the classification calls use too: no retries of its own, and {@code
     *     documentation-analysis.call-timeout}
     */
    RoutedContextMode(
            DocClassificationModel model,
            AnalysisService analysisService,
            DocAnalysisUsage usage,
            RoutedContextModeProps props) {
        this.model = model;
        this.analysisService = analysisService;
        this.usage = usage;
        this.maxAreas = props.maxAreasPerTicket();
    }

    @Override
    public String label() {
        return ContextModeType.ROUTED.configValue();
    }

    /** @throws AnalysisPromptLoadException when no routing prompt is in use */
    @Override
    public String fingerprint() {
        return Fingerprint.of(List.of(routingPromptAsSent(), Integer.toString(maxAreas)));
    }

    @Override
    public List<AnalysisPromptType> prompts() {
        return List.of(AnalysisPromptType.DOCUMENTATION_ROUTING);
    }

    @Override
    public OpenResult open(List<DocumentationPage> pages, String version, int targetInputTokens) {
        PageIndex index = PageIndex.of(pages);
        if (index.unreadableFrontmatter() > 0) {
            log.atWarn()
                    .log(
                            "Indexed {} documentation pages by their first heading: their frontmatter is not valid YAML",
                            index.unreadableFrontmatter());
        }
        if (index.areaNames().isEmpty()) {
            return new OpenResult.Unavailable(NO_AREAS);
        }
        int room = targetInputTokens - THREAD_AND_PROMPT_RESERVE;
        String limit = "documentation-analysis.target-input-tokens (" + targetInputTokens + ") less the "
                + THREAD_AND_PROMPT_RESERVE + " tokens kept for the thread and the prompt";
        int indexTokens = TokenEstimator.estimate(index.text());
        if (indexTokens > room) {
            return new OpenResult.Unavailable("The index of the documentation's pages is estimated at " + indexTokens
                    + " tokens, more than " + limit + ". With documentation-analysis.context-mode set to " + label()
                    + ", the index is sent with every ticket, so it has to fit within that.");
        }
        int tokensWithoutArea = index.tokensWithoutArea();
        if (tokensWithoutArea > room) {
            return new OpenResult.Unavailable("The pages that belong to no area are estimated at " + tokensWithoutArea
                    + " tokens, more than " + limit + ". With documentation-analysis.context-mode set to " + label()
                    + ", they are sent with every ticket, so they have to fit within that.");
        }
        for (String area : index.areaNames()) {
            int tokens = tokensWithoutArea + index.areaTokens(area);
            if (tokens > room) {
                log.atWarn()
                        .log(
                                "Area {} is estimated at {} tokens with the pages that belong to no area, more than"
                                        + " {}; its tickets will fail with {}",
                                area,
                                tokens,
                                limit,
                                RoutedDocumentationSession.AREA_TOO_LARGE);
            }
        }
        return new OpenResult.Opened(new RoutedDocumentationSession(
                version,
                index,
                model.chatModel(),
                usage,
                label(),
                this::routingPromptAsSent,
                maxAreas,
                targetInputTokens));
    }

    private String routingPromptAsSent() {
        return routingPrompt().replace(MAX_AREAS_PLACEHOLDER, Integer.toString(maxAreas));
    }

    private String routingPrompt() {
        AnalysisPrompt prompt = analysisService.inUsePrompt(AnalysisPromptType.DOCUMENTATION_ROUTING);
        if (prompt == null) {
            throw new AnalysisPromptLoadException("No documentation routing prompt version is marked as in use");
        }
        return prompt.content();
    }
}
