package com.coreeng.supportbot.docanalysis;

import static java.util.stream.Collectors.joining;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import com.coreeng.supportbot.ticket.TicketId;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.util.unit.DataSize;

class DocAnalysisUsageTest {

    private static final TicketId TICKET = new TicketId(42);

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final DocAnalysisUsage usage = new DocAnalysisUsage(registry);
    private final Logger usageLogger = (Logger) LoggerFactory.getLogger(DocAnalysisUsage.class);
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @BeforeEach
    void captureLogs() {
        logged.start();
        usageLogger.addAppender(logged);
    }

    @AfterEach
    void releaseLogs() {
        usageLogger.detachAppender(logged);
    }

    @Test
    void exportsEverySeriesOfTheWholeModeAtZeroFromStartup() {
        new DocAnalysisUsage(registry, props("whole"));

        assertThat(series(DocAnalysisUsage.TICKETS))
                .containsExactlyInAnyOrder(
                        "whole correct",
                        "whole missing",
                        "whole incorrect",
                        "whole not_applicable",
                        "whole failed",
                        "whole provider_error",
                        "whole thread_fetch_failed");
        assertThat(series(DocAnalysisUsage.UNDETERMINED_TICKETS)).containsExactly("whole");
        assertThat(series(DocAnalysisUsage.MODEL_CALLS)).containsExactly("whole classification");
        assertThat(series(DocAnalysisUsage.TOKENS))
                .containsExactlyInAnyOrder(
                        "whole classification input", "whole classification output", "whole classification thinking");
        assertThat(registry.getMeters())
                .allSatisfy(meter -> assertThat(((Counter) meter).count()).isZero());
    }

    @Test
    void exportsTheRoutingCallsSeriesTooForTheRoutedMode() {
        new DocAnalysisUsage(registry, props("ROUTED"));

        assertThat(series(DocAnalysisUsage.TICKETS)).hasSize(7).allMatch(labels -> labels.startsWith("routed "));
        assertThat(series(DocAnalysisUsage.UNDETERMINED_TICKETS)).containsExactly("routed");
        assertThat(series(DocAnalysisUsage.MODEL_CALLS))
                .containsExactlyInAnyOrder("routed routing", "routed classification");
        assertThat(series(DocAnalysisUsage.TOKENS))
                .containsExactlyInAnyOrder(
                        "routed routing input",
                        "routed routing output",
                        "routed routing thinking",
                        "routed classification input",
                        "routed classification output",
                        "routed classification thinking");
    }

    @ParameterizedTest
    @ValueSource(strings = {"whole", "routed"})
    void countsAClassificationCallAndItsTokensUnderTheSourcesMode(String mode) {
        usage.recordClassificationCall(mode, 3, 900, response(1_000, 50));

        assertThat(calls(mode, "classification")).isEqualTo(1);
        assertThat(tokens(mode, "classification", "input")).isEqualTo(1_000);
        assertThat(tokens(mode, "classification", "output")).isEqualTo(50);
        assertThat(calls(mode, "routing")).isZero();
    }

    @Test
    void countsWhatTheProvidersTotalHoldsBeyondInputAndOutputAsThinking() {
        usage.recordRoutingCall("routed", withTotal(400, 30, 630));
        usage.recordClassificationCall("routed", 3, 900, withTotal(1_000, 50, 1_450));
        usage.finishTicket(TICKET, "routed", classified(DocClassification.CORRECT));

        assertThat(tokens("routed", "routing", "thinking")).isEqualTo(200);
        assertThat(tokens("routed", "classification", "thinking")).isEqualTo(400);
        assertThat(tokens("routed", "classification", "output")).isEqualTo(50);
        assertThat(logged.list)
                .extracting(ILoggingEvent::getFormattedMessage)
                .singleElement()
                .asString()
                .endsWith("input_tokens=1400 output_tokens=80 thinking_tokens=600");
    }

    @Test
    void countsNoThinkingWhenTheTotalIsInputAndOutput() {
        usage.recordClassificationCall("whole", 3, 900, response(1_000, 50));

        assertThat(registry.find(DocAnalysisUsage.TOKENS)
                        .tag("direction", "thinking")
                        .counters())
                .isEmpty();
    }

    @Test
    void countsARoutingCallAndItsTokens() {
        usage.recordRoutingCall("routed", response(400, 30));

        assertThat(calls("routed", "routing")).isEqualTo(1);
        assertThat(tokens("routed", "routing", "input")).isEqualTo(400);
        assertThat(tokens("routed", "routing", "output")).isEqualTo(30);
        assertThat(calls("routed", "classification")).isZero();
    }

    @Test
    void countsAFailedCallOrOneWithoutUsageAsACallWithNoTokens() {
        usage.recordRoutingCall("routed", null);
        usage.recordClassificationCall(
                "routed",
                1,
                10,
                ChatResponse.builder().aiMessage(AiMessage.from("{}")).build());

        assertThat(calls("routed", "routing")).isEqualTo(1);
        assertThat(calls("routed", "classification")).isEqualTo(1);
        assertThat(registry.find(DocAnalysisUsage.TOKENS).counters()).isEmpty();
    }

    @Test
    void countsOnlyTheTokenCountsTheProviderReports() {
        usage.recordClassificationCall("whole", 1, 10, response(null, 7));

        assertThat(registry.find(DocAnalysisUsage.TOKENS)
                        .tag("direction", "input")
                        .counter())
                .isNull();
        assertThat(tokens("whole", "classification", "output")).isEqualTo(7);
    }

    @Test
    void logsWhatATicketSpentWithTheSourcesCallAndCountsTheTicketByOutcome() {
        usage.startTicket();
        usage.recordRoutingCall("routed", response(400, 30));
        usage.recordClassificationCall("routed", 3, 900, response(1_000, 50));
        usage.finishTicket(TICKET, "routed", classified(DocClassification.CORRECT));

        assertThat(messages())
                .containsExactly("Documentation analysis of ticket 42 ended: mode=routed outcome=correct pages_sent=3"
                        + " estimated_tokens=900 model_calls=2 input_tokens=1400 output_tokens=80 thinking_tokens=0");
        assertThat(logged.list.getFirst().getLevel()).isEqualTo(Level.INFO);
        assertThat(tickets("routed", "correct")).isEqualTo(1);
    }

    @Test
    void startsEachTicketFromNothingAndLogsATicketThatMadeNoCall() {
        usage.recordClassificationCall("whole", 3, 900, response(1_000, 50));
        usage.startTicket();
        usage.finishTicket(TICKET, "whole", attemptFailed());

        assertThat(messages())
                .containsExactly("Documentation analysis of ticket 42 ended: mode=whole outcome=failed pages_sent=0"
                        + " estimated_tokens=0 model_calls=0 input_tokens=0 output_tokens=0 thinking_tokens=0");
        assertThat(tickets("whole", "failed")).isEqualTo(1);
    }

    @Test
    void labelsATicketThatEndedOnTheProviderAsAProviderError() {
        usage.startTicket();
        usage.recordClassificationCall("routed", 4, 500, null);
        usage.finishTicket(TICKET, "routed", new ClassificationOutcome.ProviderFailed(TICKET, "prompt-1"));

        assertThat(messages()).singleElement().asString().contains("outcome=provider_error", "model_calls=1");
        assertThat(tickets("routed", "provider_error")).isEqualTo(1);
    }

    @Test
    void labelsATicketWhoseThreadSlackDidNotReturn() {
        usage.startTicket();
        usage.finishTicket(TICKET, "whole", new ClassificationOutcome.ThreadFetchFailed(TICKET, "prompt-1"));

        assertThat(messages()).singleElement().asString().contains("outcome=thread_fetch_failed", "model_calls=0");
        assertThat(tickets("whole", "thread_fetch_failed")).isEqualTo(1);
    }

    @Test
    void countsAnUndeterminedTicketAmongTheFailedOnesAndOnItsOwn() {
        usage.startTicket();
        usage.finishTicket(TICKET, "routed", attemptFailed(DocClassifier.UNDETERMINED));
        usage.startTicket();
        usage.finishTicket(TICKET, "routed", attemptFailed("quote_not_found"));

        assertThat(tickets("routed", "failed")).isEqualTo(2);
        assertThat(registry.get(DocAnalysisUsage.UNDETERMINED_TICKETS)
                        .tag("mode", "routed")
                        .counter()
                        .count())
                .isEqualTo(1);
    }

    @Test
    void logsWhatATicketCutShortSpentWithoutCountingTheTicket() {
        usage.startTicket();
        usage.recordClassificationCall("whole", 3, 900, response(1_000, 50));
        usage.ticketCutShort(TICKET, "whole");

        assertThat(messages())
                .containsExactly("Documentation analysis of ticket 42 ended: mode=whole outcome=cut_short pages_sent=3"
                        + " estimated_tokens=900 model_calls=1 input_tokens=1000 output_tokens=50 thinking_tokens=0");
        assertThat(registry.find(DocAnalysisUsage.TICKETS).counters()).isEmpty();
    }

    private List<String> messages() {
        return logged.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    /** The label values of each series of a metric, in the order mode, then call or outcome, then direction. */
    private List<String> series(String metric) {
        return registry.find(metric).counters().stream()
                .map(Counter::getId)
                .map(DocAnalysisUsageTest::labels)
                .toList();
    }

    private static String labels(Meter.Id id) {
        return Stream.of("mode", "outcome", "call", "direction")
                .map(id::getTag)
                .filter(Objects::nonNull)
                .collect(joining(" "));
    }

    private static DocumentationAnalysisProps props(String contextMode) {
        return new DocumentationAnalysisProps(
                true,
                150_000,
                500,
                5,
                Duration.ofHours(24),
                3,
                Duration.ofMinutes(15),
                Duration.ofMinutes(5),
                contextMode,
                new DocumentationAnalysisProps.Source(
                        "github",
                        new DocumentationAnalysisProps.GitHub(
                                "owner/docs",
                                "main",
                                "docs",
                                List.of(".md"),
                                "/tmp/documentation-analysis",
                                Duration.ofHours(24),
                                DataSize.ofMegabytes(50),
                                5000)));
    }

    private double calls(String mode, String call) {
        Counter counter = registry.find(DocAnalysisUsage.MODEL_CALLS)
                .tag("mode", mode)
                .tag("call", call)
                .counter();
        return counter == null ? 0 : counter.count();
    }

    private double tokens(String mode, String call, String direction) {
        return registry.get(DocAnalysisUsage.TOKENS)
                .tag("mode", mode)
                .tag("call", call)
                .tag("direction", direction)
                .counter()
                .count();
    }

    private double tickets(String mode, String outcome) {
        return registry.get(DocAnalysisUsage.TICKETS)
                .tag("mode", mode)
                .tag("outcome", outcome)
                .counter()
                .count();
    }

    private static ChatResponse withTotal(int input, int output, int total) {
        return ChatResponse.builder()
                .aiMessage(AiMessage.from("{}"))
                .tokenUsage(new TokenUsage(input, output, total))
                .build();
    }

    static ChatResponse response(@Nullable Integer input, @Nullable Integer output) {
        return ChatResponse.builder()
                .aiMessage(AiMessage.from("{}"))
                .tokenUsage(new TokenUsage(input, output))
                .build();
    }

    private static ClassificationOutcome classified(DocClassification classification) {
        return new ClassificationOutcome.Classified(new DocAnalysis.Result(
                TICKET,
                "prompt-1",
                classification,
                "github",
                "v1",
                "How do I rotate a deploy key?",
                null,
                List.of(),
                List.of(),
                List.of(),
                null,
                null,
                null,
                "Checked.",
                "test-model",
                Instant.parse("2026-11-20T10:00:00Z")));
    }

    private static ClassificationOutcome attemptFailed() {
        return attemptFailed("quote_not_found");
    }

    private static ClassificationOutcome attemptFailed(String reasonCode) {
        return new ClassificationOutcome.AttemptFailed(new DocAnalysis.FailedAttempt(
                TICKET, "prompt-1", Instant.parse("2026-11-20T10:00:00Z"), reasonCode, 1, true));
    }
}
