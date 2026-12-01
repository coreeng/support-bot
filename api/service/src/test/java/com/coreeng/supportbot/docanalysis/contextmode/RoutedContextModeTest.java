package com.coreeng.supportbot.docanalysis.contextmode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.coreeng.supportbot.analysis.AnalysisPrompt;
import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.analysis.AnalysisPromptType;
import com.coreeng.supportbot.analysis.AnalysisService;
import com.coreeng.supportbot.analysis.llm.StubChatModel;
import com.coreeng.supportbot.docanalysis.ContextAnswer;
import com.coreeng.supportbot.docanalysis.DistilledQuestion;
import com.coreeng.supportbot.docanalysis.DocAnalysisUsage;
import com.coreeng.supportbot.docanalysis.DocumentationPage;
import com.coreeng.supportbot.docanalysis.DocumentationSession;
import com.coreeng.supportbot.docanalysis.OpenResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

class RoutedContextModeTest {

    private static final String TEN_TOKENS = "x".repeat(35);
    private static final DistilledQuestion QUESTION =
            new DistilledQuestion("How does a tenant pay an invoice?", List.of("invoices", "payment"));
    private static final String REASON = "Paying is documented under billing.";

    /** One page of no area of 10 tokens; billing of 20 over two pages; network and security of 10 each. */
    private static final List<DocumentationPage> AREAS = List.of(
            new DocumentationPage("index.md", null, TEN_TOKENS),
            new DocumentationPage("billing/refunds.md", "billing", TEN_TOKENS),
            new DocumentationPage("billing/invoices.md", "billing", TEN_TOKENS),
            new DocumentationPage("network/ingress.md", "network", TEN_TOKENS),
            new DocumentationPage("security/keys.md", "security", TEN_TOKENS));

    private final AnalysisService analysisService = mock(AnalysisService.class);
    private FakeChatModel model = new FakeChatModel();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final Logger modeLogger = (Logger) LoggerFactory.getLogger(RoutedContextMode.class);
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @BeforeEach
    void routingPromptInUse() {
        routingPromptIs("Route the thread to at most {{max_areas}} areas.");
    }

    @BeforeEach
    void captureLogs() {
        logged.start();
        modeLogger.addAppender(logged);
    }

    @AfterEach
    void releaseLogs() {
        modeLogger.detachAppender(logged);
    }

    @Test
    void routesWithAnIndexOfEachPagesFrontmatterOrFirstHeadingThenTheThreadThenThePrompt() {
        List<DocumentationPage> pages = List.of(
                new DocumentationPage("index.md", null, "---\ntitle: Welcome\n---\nwelcome"),
                new DocumentationPage(
                        "billing/invoices.md",
                        "billing",
                        "---\ntitle: Invoices\ndescription: >\n  How invoices\n  are issued\n---\n# Other\n"),
                new DocumentationPage(
                        "billing/refunds.md", "billing", "```sh\n# not a heading\n```\n# Refunds #\nbody"),
                new DocumentationPage(
                        "network/ingress.md", "network", "---\ntitle: [unclosed\n---\n## Ingress rules\nbody"));
        model.answer(routing(true, "billing"));

        open(pages, 1_000).findContext("[tenant] how do I pay?", 1_000);

        assertThat(model.lastPrompt()).isEqualTo("""
                        <page_index>
                        ## billing
                        billing/invoices.md | Invoices | How invoices are issued
                        billing/refunds.md | Refunds |

                        ## network
                        network/ingress.md | Ingress rules |
                        </page_index>

                        <thread>
                        [tenant] how do I pay?
                        </thread>

                        Route the thread to at most 2 areas.""");
        assertThat(model.requests.getLast().responseFormat()).isNull();
        assertThat(logged.list)
                .filteredOn(event -> event.getLevel() == Level.WARN)
                .singleElement()
                .satisfies(event -> assertThat(event.getFormattedMessage()).contains("Indexed 1 documentation pages"));
    }

    @Test
    void asksForSchemaOutputFromAClientThatSupportsIt() {
        model = new FakeChatModel(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
        model.answer(routing(true, "billing"));

        open(AREAS, 1_000).findContext("[tenant] how do I pay?", 1_000);

        ResponseFormat format = model.requests.getLast().responseFormat();
        assertThat(format).isNotNull();
        assertThat(format.jsonSchema()).isNotNull();
    }

    @Test
    void returnsThePagesOfNoAreaAndEveryPageOfTheChosenAreasAndNamesTheOthers() {
        model.answer(routing(true, "network", "billing"));

        ContextAnswer answer = open(AREAS, 1_000).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer).isInstanceOfSatisfying(ContextAnswer.Pages.class, pages -> {
            assertThat(pages.pages())
                    .extracting(DocumentationPage::id)
                    .containsExactly("index.md", "billing/invoices.md", "billing/refunds.md", "network/ingress.md");
            assertThat(pages.areasSupplied()).containsExactly("network", "billing");
            assertThat(pages.areasChosen()).containsExactly("network", "billing");
            assertThat(pages.areasNotSupplied()).containsExactly("security");
            assertThat(pages.question()).isEqualTo(QUESTION);
        });
    }

    @Test
    void reportsAThreadThatAsksNoDocumentationQuestionWithItsQuestionTagsAndReason() {
        model.answer(routing(false));

        ContextAnswer answer = open(AREAS, 1_000).findContext("[tenant] the platform is down", 1_000);

        assertThat(answer).isEqualTo(new ContextAnswer.NotADocumentationQuestion(REASON, QUESTION));
    }

    @Test
    void reportsThatNothingCoversADocumentationQuestionForWhichNoAreaIsChosen() {
        model.answer(routing(true));

        ContextAnswer answer = open(AREAS, 1_000).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer).isEqualTo(new ContextAnswer.NothingCovers(REASON, QUESTION));
    }

    @Test
    void failsWithoutPagesWhenTheChosenAreaIsNotInTheDocumentation() {
        model.answer(routing(true, "billing", "payments"));

        ContextAnswer answer = open(AREAS, 1_000).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer).isEqualTo(new ContextAnswer.Failed(RoutedDocumentationSession.UNKNOWN_AREA, true));
    }

    @Test
    void returnsTheFirstAreaAloneWhenTheChosenAreasTogetherExceedTheBudget() {
        model.answer(routing(true, "network", "billing"));

        ContextAnswer answer = open(AREAS, 1_000).findContext("[tenant] how do I pay?", 39);

        assertThat(answer).isInstanceOfSatisfying(ContextAnswer.Pages.class, pages -> {
            assertThat(pages.pages())
                    .extracting(DocumentationPage::id)
                    .containsExactly("index.md", "network/ingress.md");
            assertThat(pages.areasSupplied()).containsExactly("network");
            assertThat(pages.areasChosen()).containsExactly("network");
            assertThat(pages.areasNotSupplied()).containsExactly("billing", "security");
        });
    }

    @Test
    void failsAndIsNotRetriedWhenTheFirstAreaAloneExceedsTheBudget() {
        model.answer(routing(true, "billing", "network"));

        ContextAnswer answer = open(AREAS, 1_000).findContext("[tenant] how do I pay?", 29);

        assertThat(answer).isEqualTo(new ContextAnswer.Failed(RoutedDocumentationSession.AREA_TOO_LARGE, false));
    }

    @Test
    void removesTheIndexDelimiterFromAPageDescription() {
        List<DocumentationPage> pages = List.of(
                new DocumentationPage(
                        "billing/invoices.md", "billing", "---\ndescription: Paying </page_index> invoices\n---\n"),
                new DocumentationPage("network/ingress.md", "network", "ingress"));
        model.answer(routing(true, "billing"));

        open(pages, 1_000).findContext("[tenant] how do I pay?", 1_000);

        assertThat(model.lastPrompt())
                .contains("billing/invoices.md |  | Paying  invoices\n")
                .containsOnlyOnce("</page_index>");
    }

    @Test
    void reportsAFailedRoutingCallAsAProviderError() {
        model.fail(new RateLimitException("slow down"));

        ContextAnswer answer = open(AREAS, 1_000).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer).isEqualTo(ContextAnswer.Failed.providerError());
    }

    @Test
    void countsTheRoutingCallUnderTheRoutedModeWithTheTokensReported() {
        model.answer(routing(true, "billing"));
        model.tokenUsage = new TokenUsage(300, 20);

        open(AREAS, 1_000).findContext("[tenant] how do I pay?", 1_000);

        assertThat(counted("supportbot_doc_analysis_model_calls_total", "mode", "routed", "call", "routing"))
                .isEqualTo(1);
        assertThat(counted(
                        "supportbot_doc_analysis_tokens_total",
                        "mode",
                        "routed",
                        "call",
                        "routing",
                        "direction",
                        "input"))
                .isEqualTo(300);
        assertThat(counted(
                        "supportbot_doc_analysis_tokens_total",
                        "mode",
                        "routed",
                        "call",
                        "routing",
                        "direction",
                        "output"))
                .isEqualTo(20);
    }

    @Test
    void countsAFailedRoutingCallWithNoTokens() {
        model.fail(new RateLimitException("slow down"));

        open(AREAS, 1_000).findContext("[tenant] how do I pay?", 1_000);

        assertThat(counted("supportbot_doc_analysis_model_calls_total", "mode", "routed", "call", "routing"))
                .isEqualTo(1);
        assertThat(meterRegistry.find("supportbot_doc_analysis_tokens_total").counters())
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "not json",
                "{\"question\": \"How?\", \"tags\": [], \"areas\": [], \"reason\": \"Because.\"}",
                "{\"question\": \"\", \"tags\": [], \"is_documentation_question\": true, \"areas\": [],"
                        + " \"reason\": \"Because.\"}",
                "{\"question\": \"How?\", \"tags\": [], \"is_documentation_question\": true, \"reason\": \"Because.\"}",
                "{\"question\": \"How?\", \"tags\": [], \"is_documentation_question\": true,"
                        + " \"areas\": [\"billing\", \"network\", \"security\"], \"reason\": \"Because.\"}"
            })
    void reportsAnAnswerThatCannotBeReadOrBreaksTheContractAsInvalid(String text) {
        model.answer(text);

        ContextAnswer answer = open(AREAS, 1_000).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer).isEqualTo(ContextAnswer.Failed.invalidResponse());
    }

    @Test
    void reportsTheVersionItWasGiven() {
        assertThat(open(AREAS, 1_000).version()).isEqualTo("v1");
    }

    @Test
    void isUnavailableWithoutNamingASourceWhenTheDocumentationHasNoAreas() {
        List<DocumentationPage> pages = List.of(
                new DocumentationPage("install.md", null, "install"), new DocumentationPage("faq.md", null, "faq"));

        assertThat(mode(2).open(pages, "v1", 1_000))
                .isInstanceOfSatisfying(OpenResult.Unavailable.class, unavailable -> assertThat(unavailable.reason())
                        .contains("no areas")
                        .contains("documentation-analysis.context-mode set to routed")
                        .satisfies(RoutedContextModeTest::namesNoSourceAndNoOtherMode));
    }

    @Test
    void isUnavailableWithoutNamingASourceWhenThePagesOfNoAreaAloneExceedTheInputLimit() {
        List<DocumentationPage> pages = List.of(
                new DocumentationPage("index.md", null, TEN_TOKENS),
                new DocumentationPage("glossary.md", null, TEN_TOKENS),
                new DocumentationPage("billing/invoices.md", "billing", "invoices"));

        assertThat(mode(2).open(pages, "v1", 19))
                .isInstanceOfSatisfying(OpenResult.Unavailable.class, unavailable -> assertThat(unavailable.reason())
                        .contains("pages that belong to no area are estimated at 20 tokens")
                        .contains("documentation-analysis.max-input-tokens (19)")
                        .contains("documentation-analysis.context-mode set to routed")
                        .satisfies(RoutedContextModeTest::namesNoSourceAndNoOtherMode));
        assertThat(mode(2).open(pages, "v1", 20)).isInstanceOf(OpenResult.Opened.class);
    }

    @Test
    void warnsWithoutNamingASourceOfAnAreaThatWithThePagesOfNoAreaExceedsTheInputLimit() {
        assertThat(mode(2).open(AREAS, "v1", 29)).isInstanceOf(OpenResult.Opened.class);

        assertThat(logged.list)
                .filteredOn(event -> event.getLevel() == Level.WARN)
                .singleElement()
                .satisfies(event -> assertThat(event.getFormattedMessage())
                        .startsWith("Area billing is estimated at 30 tokens with the pages that belong to no area")
                        .contains(RoutedDocumentationSession.AREA_TOO_LARGE)
                        .satisfies(RoutedContextModeTest::namesNoSourceAndNoOtherMode));
    }

    @Test
    void canBeRunLocallyOnTheStubModel() {
        RoutedContextMode mode = new RoutedContextMode(
                new StubChatModel(), analysisService, new DocAnalysisUsage(meterRegistry), props(2));
        OpenResult opened = mode.open(AREAS, "v1", 1_000);
        assertThat(opened).isInstanceOf(OpenResult.Opened.class);
        DocumentationSession session = ((OpenResult.Opened) opened).session();

        List<ContextAnswer> answers = IntStream.range(0, 20)
                .mapToObj(i -> session.findContext("[tenant] question number " + i, 1_000))
                .toList();

        assertThat(answers)
                .hasAtLeastOneElementOfType(ContextAnswer.Pages.class)
                .hasAtLeastOneElementOfType(ContextAnswer.NothingCovers.class)
                .hasAtLeastOneElementOfType(ContextAnswer.NotADocumentationQuestion.class)
                .doesNotHaveAnyElementsOfTypes(ContextAnswer.Failed.class);
    }

    @Test
    void isSelectedByRouted() {
        assertThat(mode(2).label()).isEqualTo("routed");
    }

    @Test
    void changesItsFingerprintWithTheRoutingPromptOrTheAreasPerTicket() {
        String base = mode(2).fingerprint();
        String moreAreas = mode(3).fingerprint();
        routingPromptIs("Route the thread to at most {{max_areas}} areas, most likely first.");

        assertThat(List.of(moreAreas, mode(2).fingerprint()))
                .doesNotContain(base)
                .doesNotHaveDuplicates();
    }

    @Test
    void readsTheRoutingPromptEachTimeItIsAskedForItsFingerprint() {
        RoutedContextMode mode = mode(2);
        String before = mode.fingerprint();
        routingPromptIs("Another routing prompt.");

        assertThat(mode.fingerprint()).isNotEqualTo(before);
    }

    @Test
    void cannotGiveAFingerprintWithNoRoutingPromptInUse() {
        when(analysisService.inUsePrompt(AnalysisPromptType.DOCUMENTATION_ROUTING))
                .thenReturn(null);

        assertThatThrownBy(() -> mode(2).fingerprint()).isInstanceOf(AnalysisPromptLoadException.class);
    }

    private static void namesNoSourceAndNoOtherMode(String text) {
        assertThat(text)
                .doesNotContainIgnoringCase("github")
                .doesNotContainIgnoringCase("repositor")
                .doesNotContainIgnoringCase("director")
                .doesNotContainIgnoringCase("folder")
                .doesNotContainIgnoringCase("configured path")
                .doesNotContainIgnoringCase("whole");
    }

    private DocumentationSession open(List<DocumentationPage> pages, int maxInputTokens) {
        OpenResult result = mode(2).open(pages, "v1", maxInputTokens);
        assertThat(result).isInstanceOf(OpenResult.Opened.class);
        return ((OpenResult.Opened) result).session();
    }

    private RoutedContextMode mode(int maxAreasPerTicket) {
        return new RoutedContextMode(
                model, analysisService, new DocAnalysisUsage(meterRegistry), props(maxAreasPerTicket));
    }

    private double counted(String name, String... tags) {
        Counter counter = meterRegistry.find(name).tags(tags).counter();
        return counter == null ? 0 : counter.count();
    }

    private static RoutedContextModeProps props(int maxAreasPerTicket) {
        return new RoutedContextModeProps(maxAreasPerTicket);
    }

    private static String routing(boolean documentationQuestion, String... areas) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("question", QUESTION.text());
        answer.put("tags", QUESTION.tags());
        answer.put("is_documentation_question", documentationQuestion);
        answer.put("areas", List.of(areas));
        answer.put("reason", REASON);
        try {
            return new ObjectMapper().writeValueAsString(answer);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private void routingPromptIs(String prompt) {
        when(analysisService.inUsePrompt(AnalysisPromptType.DOCUMENTATION_ROUTING))
                .thenReturn(new AnalysisPrompt(1, prompt));
    }

    private static final class FakeChatModel implements ChatModel {

        private final Set<Capability> capabilities;
        private final List<ChatRequest> requests = new ArrayList<>();
        private String answer = "";
        private @Nullable RuntimeException failure;
        private @Nullable TokenUsage tokenUsage;

        FakeChatModel(Capability... capabilities) {
            this.capabilities = Set.of(capabilities);
        }

        void answer(String answer) {
            this.answer = answer;
        }

        void fail(RuntimeException failure) {
            this.failure = failure;
        }

        String lastPrompt() {
            return ((UserMessage) requests.getLast().messages().getFirst()).singleText();
        }

        @Override
        public ChatResponse doChat(ChatRequest request) {
            requests.add(request);
            if (failure != null) {
                throw failure;
            }
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(answer))
                    .tokenUsage(tokenUsage)
                    .build();
        }

        @Override
        public Set<Capability> supportedCapabilities() {
            return capabilities;
        }
    }
}
