package com.coreeng.supportbot.docanalysis.contextmode;

import static dev.langchain4j.model.chat.Capability.RESPONSE_FORMAT_JSON_SCHEMA;

import com.coreeng.supportbot.docanalysis.ContextAnswer;
import com.coreeng.supportbot.docanalysis.DistilledQuestion;
import com.coreeng.supportbot.docanalysis.DocAnalysisUsage;
import com.coreeng.supportbot.docanalysis.DocumentationSession;
import com.coreeng.supportbot.docanalysis.InputTag;
import com.coreeng.supportbot.docanalysis.ModelInput;
import com.coreeng.supportbot.docanalysis.TokenEstimator;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;

/**
 * Asks the model which areas could answer each thread, and returns their pages with the pages that
 * belong to no area, or those pages alone when no area could.
 *
 * <p>A session serves one run, which asks for one ticket at a time on one thread. It keeps the
 * routing answer of the ticket in hand until {@link #ticketDone()}, so that when the run retries the
 * ticket after its classification call failed, the routing call is not made again.
 */
@Slf4j
final class RoutedDocumentationSession implements DocumentationSession {

    /** The routing call named an area the index does not hold. Another call may name the right one. */
    static final String UNKNOWN_AREA = "unknown_area";

    /**
     * The first area chosen, with the pages that belong to no area, is over the budget. Retryable,
     * as {@link ContextAnswer.Failed#CONTEXT_TOO_LARGE} is when the pages take a ticket over: the
     * area may be split, or shrink, by a later documentation commit.
     */
    static final String AREA_TOO_LARGE = "area_too_large";

    private final String version;
    private final PageIndex index;
    private final ChatModel chatModel;
    private final DocAnalysisUsage usage;
    private final String mode;
    private final Supplier<String> instructions;
    private final int maxAreas;
    private final int targetInputTokens;

    /** The routing answer read for the ticket in hand, with the thread and prompt it answered. */
    private @Nullable Routed routed;

    private record Routed(String thread, String prompt, RoutingAnswer answer) {}

    /**
     * @param mode the label the routing call is counted under
     * @param instructions the routing prompt as it is sent, read for each thread
     */
    RoutedDocumentationSession(
            String version,
            PageIndex index,
            ChatModel chatModel,
            DocAnalysisUsage usage,
            String mode,
            Supplier<String> instructions,
            int maxAreas,
            int targetInputTokens) {
        this.version = version;
        this.index = index;
        this.chatModel = chatModel;
        this.usage = usage;
        this.mode = mode;
        this.instructions = instructions;
        this.maxAreas = maxAreas;
        this.targetInputTokens = targetInputTokens;
    }

    @Override
    public String version() {
        return version;
    }

    @Override
    public ContextAnswer findContext(String thread, int budget) {
        String prompt = instructions.get();
        String input = ModelInput.start()
                .part(InputTag.PAGE_INDEX, index.text())
                .part(InputTag.THREAD, thread)
                .instructions(prompt);
        // The budget is what the classifying call has left for pages. This call sends the index and
        // its own prompt instead, so it is sized on its own.
        if (TokenEstimator.estimate(input) > targetInputTokens) {
            // As in the classifying call: retryable when the documentation's index takes it over, as
            // the index changes with each documentation commit; not when the thread and the prompt
            // are over on their own, as neither changes for the ticket under one prompt ID.
            boolean retryable = TokenEstimator.estimate(thread) + TokenEstimator.estimate(prompt) <= targetInputTokens;
            return new ContextAnswer.Failed(ContextAnswer.Failed.CONTEXT_TOO_LARGE, retryable);
        }

        RoutingAnswer answer;
        Routed kept = routed;
        if (kept != null && kept.thread().equals(thread) && kept.prompt().equals(prompt)) {
            answer = kept.answer();
        } else {
            ChatResponse response;
            try {
                response = chatModel.chat(request(input));
            } catch (RuntimeException e) {
                usage.recordRoutingCall(mode, null);
                log.warn("The documentation routing call failed", e);
                return ContextAnswer.Failed.providerError();
            }
            // Counted only when the call is made: a retry that reuses the kept answer makes none.
            usage.recordRoutingCall(mode, response);
            Optional<RoutingAnswer> parsed =
                    RoutingAnswer.parse(response.aiMessage().text());
            if (parsed.isEmpty()) {
                return ContextAnswer.Failed.invalidResponse();
            }
            answer = parsed.get();
            routed = new Routed(thread, prompt, answer);
        }
        // The pages of no area are sent whatever is chosen, so naming their heading chooses nothing.
        List<String> areas = answer.areas().stream()
                .filter(area -> !area.equals(PageIndex.NO_AREA))
                .toList();
        if (areas.size() > maxAreas) {
            return ContextAnswer.Failed.invalidResponse();
        }
        DistilledQuestion question = new DistilledQuestion(answer.question(), answer.tags());
        if (!answer.documentationQuestion()) {
            return new ContextAnswer.NotADocumentationQuestion(answer.reason(), question);
        }
        if (areas.isEmpty()) {
            // No area covers the question, but a page of no area may still answer it.
            return index.hasPagesWithoutArea()
                    ? index.answer(List.of(), question)
                    : new ContextAnswer.NothingCovers(answer.reason(), question);
        }
        if (!index.areaNames().containsAll(areas)) {
            return new ContextAnswer.Failed(UNKNOWN_AREA, true);
        }
        ContextAnswer.Pages chosen = index.answer(areas, question);
        if (chosen.estimatedTokens() <= budget) {
            return chosen;
        }
        ContextAnswer.Pages first = index.answer(List.of(areas.getFirst()), question);
        if (first.estimatedTokens() <= budget) {
            return first;
        }
        return new ContextAnswer.Failed(AREA_TOO_LARGE, true);
    }

    @Override
    public void ticketDone() {
        routed = null;
    }

    private ChatRequest request(String input) {
        ChatRequest.Builder request = ChatRequest.builder().messages(UserMessage.from(input));
        if (chatModel.supportedCapabilities().contains(RESPONSE_FORMAT_JSON_SCHEMA)) {
            request.responseFormat(RoutingAnswer.RESPONSE_FORMAT);
        }
        return request.build();
    }
}
