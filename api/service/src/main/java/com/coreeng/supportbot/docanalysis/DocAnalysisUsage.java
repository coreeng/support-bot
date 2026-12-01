package com.coreeng.supportbot.docanalysis;

import com.coreeng.supportbot.config.ConditionalOnLlmEnabled;
import com.coreeng.supportbot.ticket.TicketId;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Counts the model calls documentation analysis makes and the tokens the provider reports for them,
 * and logs what each ticket spent when its analysis ends. Every label is one of a fixed set.
 *
 * <p>A run classifies one ticket at a time, so the calls recorded between {@link #startTicket()} and
 * {@link #finishTicket} are that ticket's, a context mode's own calls and retried calls included.
 */
@Component
@ConditionalOnLlmEnabled
@ConditionalOnProperty(name = "documentation-analysis.enabled", havingValue = "true")
@Slf4j
public class DocAnalysisUsage {

    static final String TICKETS = "supportbot_doc_analysis_tickets_total";
    static final String MODEL_CALLS = "supportbot_doc_analysis_model_calls_total";
    static final String TOKENS = "supportbot_doc_analysis_tokens_total";

    static final String ROUTING = "routing";
    static final String CLASSIFICATION = "classification";
    static final String FAILED = "failed";
    static final String THREAD_FETCH_FAILED = "thread_fetch_failed";

    private final MeterRegistry meterRegistry;
    private TicketSpend ticket = new TicketSpend();

    public DocAnalysisUsage(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /**
     * @param mode the label of the context mode making the call, as its source's {@link
     *     DocumentationSource#mode()}
     * @param response null when the call failed; the call still counts, with no tokens
     */
    public synchronized void recordRoutingCall(String mode, @Nullable ChatResponse response) {
        record(mode, ROUTING, response);
    }

    synchronized void recordClassificationCall(
            String mode, int pagesSent, int estimatedTokens, @Nullable ChatResponse response) {
        record(mode, CLASSIFICATION, response);
        ticket.pagesSent = pagesSent;
        ticket.estimatedTokens = estimatedTokens;
    }

    synchronized void startTicket() {
        ticket = new TicketSpend();
    }

    synchronized void finishTicket(TicketId ticketId, String mode, ClassificationOutcome outcome) {
        String label = outcome(outcome);
        Counter.builder(TICKETS)
                .description("Tickets whose documentation analysis ended, by outcome")
                .tag("mode", mode)
                .tag("outcome", label)
                .register(meterRegistry)
                .increment();
        log.info(
                "Documentation analysis of ticket {} ended: mode={} outcome={} pages_sent={} estimated_tokens={}"
                        + " model_calls={} input_tokens={} output_tokens={}",
                ticketId.id(),
                mode,
                label,
                ticket.pagesSent,
                ticket.estimatedTokens,
                ticket.calls,
                ticket.inputTokens,
                ticket.outputTokens);
    }

    private void record(String mode, String call, @Nullable ChatResponse response) {
        Counter.builder(MODEL_CALLS)
                .description("Model calls made by documentation analysis, retried calls included")
                .tag("mode", mode)
                .tag("call", call)
                .register(meterRegistry)
                .increment();
        ticket.calls++;
        TokenUsage usage = response == null ? null : response.tokenUsage();
        if (usage == null) {
            return;
        }
        Integer input = usage.inputTokenCount();
        if (input != null) {
            tokens(mode, call, "input").increment(input);
            ticket.inputTokens += input;
        }
        Integer output = usage.outputTokenCount();
        if (output != null) {
            tokens(mode, call, "output").increment(output);
            ticket.outputTokens += output;
        }
    }

    private Counter tokens(String mode, String call, String direction) {
        return Counter.builder(TOKENS)
                .description("Tokens the provider reported for documentation analysis model calls")
                .tag("mode", mode)
                .tag("call", call)
                .tag("direction", direction)
                .register(meterRegistry);
    }

    private static String outcome(ClassificationOutcome outcome) {
        return switch (outcome) {
            case ClassificationOutcome.Classified classified ->
                classified.result().classification().code();
            case ClassificationOutcome.AttemptFailed ignored -> FAILED;
            case ClassificationOutcome.ProviderFailed ignored -> ContextAnswer.Failed.PROVIDER_ERROR;
            case ClassificationOutcome.ThreadFetchFailed ignored -> THREAD_FETCH_FAILED;
        };
    }

    private static final class TicketSpend {
        private int pagesSent;
        private int estimatedTokens;
        private int calls;
        private long inputTokens;
        private long outputTokens;
    }
}
