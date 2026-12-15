package com.coreeng.supportbot.docanalysis;

import com.coreeng.supportbot.config.ConditionalOnLlmEnabled;
import com.coreeng.supportbot.config.ContextModeType;
import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import com.coreeng.supportbot.ticket.TicketId;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Counts the model calls documentation analysis makes and the tokens the provider reports for them,
 * and logs what each ticket spent when its analysis ends. Every label is one of a fixed set.
 *
 * <p>A run classifies one ticket at a time, so the calls recorded between {@link #startTicket()} and
 * {@link #finishTicket} are that ticket's, a context mode's own calls and retried calls included. The
 * client documentation analysis calls through makes no retries of its own, so each call counted is one
 * request to the provider.
 */
@Component
@ConditionalOnLlmEnabled
@ConditionalOnProperty(name = "documentation-analysis.enabled", havingValue = "true")
@Slf4j
public class DocAnalysisUsage {

    static final String TICKETS = "supportbot_doc_analysis_tickets_total";
    static final String UNDETERMINED_TICKETS = "supportbot_doc_analysis_undetermined_tickets_total";
    static final String MODEL_CALLS = "supportbot_doc_analysis_model_calls_total";
    static final String TOKENS = "supportbot_doc_analysis_tokens_total";

    static final String ROUTING = "routing";
    static final String CLASSIFICATION = "classification";
    static final String FAILED = "failed";
    static final String THREAD_FETCH_FAILED = "thread_fetch_failed";
    /** Logged for a ticket whose analysis threw: it is not counted as a ticket. */
    static final String CUT_SHORT = "cut_short";

    private final MeterRegistry meterRegistry;
    private TicketSpend ticket = new TicketSpend();

    public DocAnalysisUsage(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /**
     * Exports every series of the selected context mode at zero from startup. A series that first
     * appeared with a value would lose that value from a rate or an increase over it.
     */
    @Autowired
    public DocAnalysisUsage(MeterRegistry meterRegistry, DocumentationAnalysisProps props) {
        this(meterRegistry);
        ContextModeType selected = props.selectedContextMode();
        String mode = selected.configValue();
        Stream.concat(
                        Stream.of(DocClassification.values()).map(DocClassification::code),
                        Stream.of(FAILED, ContextAnswer.Failed.PROVIDER_ERROR, THREAD_FETCH_FAILED))
                .forEach(outcome -> tickets(mode, outcome));
        undeterminedTickets(mode);
        for (String call :
                selected == ContextModeType.ROUTED ? List.of(ROUTING, CLASSIFICATION) : List.of(CLASSIFICATION)) {
            calls(mode, call);
            tokens(mode, call, "input");
            tokens(mode, call, "output");
            tokens(mode, call, "thinking");
        }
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
        tickets(mode, label).increment();
        if (outcome instanceof ClassificationOutcome.AttemptFailed failed
                && failed.attempt().reasonCode().equals(DocClassifier.UNDETERMINED)) {
            undeterminedTickets(mode).increment();
        }
        logSpend(ticketId, mode, label);
    }

    /**
     * Logs what a ticket whose analysis threw had spent, as {@link #CUT_SHORT}. It is not counted as a
     * ticket, but its calls were counted as they were made.
     */
    synchronized void ticketCutShort(TicketId ticketId, String mode) {
        logSpend(ticketId, mode, CUT_SHORT);
    }

    private void logSpend(TicketId ticketId, String mode, String label) {
        log.info(
                "Documentation analysis of ticket {} ended: mode={} outcome={} pages_sent={} estimated_tokens={}"
                        + " model_calls={} input_tokens={} output_tokens={} thinking_tokens={}",
                ticketId.id(),
                mode,
                label,
                ticket.pagesSent,
                ticket.estimatedTokens,
                ticket.calls,
                ticket.inputTokens,
                ticket.outputTokens,
                ticket.thinkingTokens);
    }

    private void record(String mode, String call, @Nullable ChatResponse response) {
        calls(mode, call).increment();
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
        // Some providers report a model's thinking apart from its output, and only in the total.
        Integer total = usage.totalTokenCount();
        if (total != null && input != null && output != null && total > input + output) {
            int thinking = total - input - output;
            tokens(mode, call, "thinking").increment(thinking);
            ticket.thinkingTokens += thinking;
        }
    }

    private Counter tickets(String mode, String outcome) {
        return Counter.builder(TICKETS)
                .description("Tickets whose documentation analysis ended, by outcome")
                .tag("mode", mode)
                .tag("outcome", outcome)
                .register(meterRegistry);
    }

    private Counter undeterminedTickets(String mode) {
        return Counter.builder(UNDETERMINED_TICKETS)
                .description("Tickets whose documentation analysis ended undetermined, a subset of the failed ones")
                .tag("mode", mode)
                .register(meterRegistry);
    }

    private Counter calls(String mode, String call) {
        return Counter.builder(MODEL_CALLS)
                .description("Model calls made by documentation analysis, the run's retries and failed calls included")
                .tag("mode", mode)
                .tag("call", call)
                .register(meterRegistry);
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
        private long thinkingTokens;
    }
}
