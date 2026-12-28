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
import com.coreeng.supportbot.docanalysis.DocClassificationModel;
import com.coreeng.supportbot.docanalysis.DocumentationPage;
import com.coreeng.supportbot.docanalysis.DocumentationSession;
import com.coreeng.supportbot.docanalysis.OpenResult;
import com.coreeng.supportbot.docanalysis.TokenEstimator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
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

    private static final DistilledQuestion QUESTION =
            new DistilledQuestion("How does a tenant pay an invoice?", List.of("invoices", "payment"));
    private static final String REASON = "Paying is documented under billing.";
    private static final int RESERVE = ContextMode.THREAD_AND_PROMPT_RESERVE;
    private static final int LIMIT = RESERVE + 1_000;

    /** One page of no area of 20 tokens; billing of 40 over two pages; network and security of 20 each. */
    private static final List<DocumentationPage> AREAS = List.of(
            twentyTokens("index.md", null),
            twentyTokens("billing/refunds.md", "billing"),
            twentyTokens("billing/invoices.md", "billing"),
            twentyTokens("network/ingress.md", "network"),
            twentyTokens("security/keys.md", "security"));

    /** The same documentation without its page of no area. */
    private static final List<DocumentationPage> ONLY_AREAS = AREAS.subList(1, AREAS.size());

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

        open(pages, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        assertThat(model.lastPrompt()).isEqualTo("""
                        <page_index>
                        ## (no area)
                        index.md | Welcome |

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

        open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        ResponseFormat format = model.requests.getLast().responseFormat();
        assertThat(format).isNotNull();
        assertThat(format.jsonSchema()).isNotNull();
        assertThat(format.jsonSchema().rootElement()).isInstanceOfSatisfying(JsonObjectSchema.class, schema -> {
            assertThat(schema.properties())
                    .containsOnlyKeys("question", "tags", "is_documentation_question", "areas", "reason");
            assertThat(schema.required())
                    .containsExactlyInAnyOrderElementsOf(schema.properties().keySet());
        });
    }

    @Test
    void returnsThePagesOfNoAreaAndEveryPageOfTheChosenAreasAndNamesTheOthers() {
        model.answer(routing(true, "network", "billing"));

        ContextAnswer answer = open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);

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

        ContextAnswer answer = open(AREAS, LIMIT).findContext("[tenant] the platform is down", 1_000);

        assertThat(answer).isEqualTo(new ContextAnswer.NotADocumentationQuestion(REASON, QUESTION));
    }

    @Test
    void reportsThatNothingCoversADocumentationQuestionForWhichNoAreaIsChosenWhenEveryPageBelongsToAnArea() {
        model.answer(routing(true));

        ContextAnswer answer = open(ONLY_AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer).isEqualTo(new ContextAnswer.NothingCovers(REASON, QUESTION));
    }

    @Test
    void returnsThePagesOfNoAreaAloneForADocumentationQuestionForWhichNoAreaIsChosen() {
        model.answer(routing(true));

        ContextAnswer answer = open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer).isInstanceOfSatisfying(ContextAnswer.Pages.class, pages -> {
            assertThat(pages.pages()).extracting(DocumentationPage::id).containsExactly("index.md");
            assertThat(pages.areasSupplied()).isEmpty();
            assertThat(pages.areasChosen()).isEmpty();
            assertThat(pages.areasNotSupplied()).containsExactly("billing", "network", "security");
            assertThat(pages.question()).isEqualTo(QUESTION);
        });
    }

    @Test
    void ignoresTheHeadingOfThePagesOfNoAreaWhenItIsNamedAsAnArea() {
        model.answer(routing(true, "billing", "(no area)", "network"));

        ContextAnswer answer = open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer).isInstanceOfSatisfying(ContextAnswer.Pages.class, pages -> assertThat(pages.areasChosen())
                .containsExactly("billing", "network"));
    }

    @Test
    void failsWithoutPagesWhenTheChosenAreaIsNotInTheDocumentation() {
        model.answer(routing(true, "billing", "payments"));

        ContextAnswer answer = open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer).isEqualTo(new ContextAnswer.Failed(RoutedDocumentationSession.UNKNOWN_AREA, true));
    }

    @Test
    void indexesAPageWhoseFrontmatterHasNoTitleByItsFirstHeading() {
        List<DocumentationPage> pages = List.of(new DocumentationPage(
                "billing/paying.md", "billing", "---\ndescription: About paying\n---\n# Paying\nbody"));
        model.answer(routing(true, "billing"));

        open(pages, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        assertThat(model.lastPrompt()).contains("billing/paying.md | Paying | About paying\n");
    }

    @Test
    void returnsEveryChosenAreaWhenTogetherTheyAreExactlyTheBudget() {
        model.answer(routing(true, "network", "billing"));

        ContextAnswer answer = open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 80);

        assertThat(answer).isInstanceOfSatisfying(ContextAnswer.Pages.class, pages -> assertThat(pages.areasChosen())
                .containsExactly("network", "billing"));
    }

    @Test
    void returnsTheFirstAreaAloneWhenTheChosenAreasTogetherExceedTheBudget() {
        model.answer(routing(true, "network", "billing"));

        ContextAnswer answer = open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 79);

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
    void failsAndIsRetriedLaterWhenTheFirstAreaAloneExceedsTheBudget() {
        model.answer(routing(true, "billing", "network"));

        ContextAnswer answer = open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 59);

        assertThat(answer).isEqualTo(new ContextAnswer.Failed(RoutedDocumentationSession.AREA_TOO_LARGE, true));
    }

    @Test
    void returnsTheFirstAreaWhenItIsExactlyTheBudget() {
        model.answer(routing(true, "billing", "network"));

        ContextAnswer answer = open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 60);

        assertThat(answer).isInstanceOfSatisfying(ContextAnswer.Pages.class, pages -> assertThat(pages.areasChosen())
                .containsExactly("billing"));
    }

    @Test
    void failsWithoutCallingTheModelAndIsNotRetriedWhenTheThreadAndPromptAloneExceedTheInputLimit() {
        String thread = "[tenant] " + "x".repeat(LIMIT * 4);

        ContextAnswer answer = open(AREAS, LIMIT).findContext(thread, 1_000);

        assertThat(answer).isEqualTo(new ContextAnswer.Failed(ContextAnswer.Failed.CONTEXT_TOO_LARGE, false));
        assertThat(model.requests).isEmpty();
    }

    @Test
    void failsWithoutCallingTheModelAndIsRetriedLaterWhenTheIndexTakesTheRoutingCallOverTheInputLimit() {
        int indexTokens = TokenEstimator.estimate(PageIndex.of(AREAS).text());
        // With the prompt, under the limit; with the index too, over it.
        String thread = "[tenant] " + "x".repeat((LIMIT - indexTokens) * 7 / 2);
        assertThat(TokenEstimator.estimate(thread) + TokenEstimator.estimate("Route the thread to at most 2 areas."))
                .isLessThanOrEqualTo(LIMIT);

        ContextAnswer answer = open(AREAS, LIMIT).findContext(thread, 1_000);

        assertThat(answer).isEqualTo(new ContextAnswer.Failed(ContextAnswer.Failed.CONTEXT_TOO_LARGE, true));
        assertThat(model.requests).isEmpty();
    }

    @Test
    void countsAnAreaNamedTwiceOnce() {
        model.answer("{\"question\": \"How?\", \"tags\": [], \"is_documentation_question\": true,"
                + " \"areas\": [\"billing\", \"billing\", \"network\"], \"reason\": \"Because.\"}");

        ContextAnswer answer = open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer).isInstanceOfSatisfying(ContextAnswer.Pages.class, pages -> assertThat(pages.areasChosen())
                .containsExactly("billing", "network"));
    }

    @Test
    void readsAnAnswerInACodeFenceAndOneWhoseTagsAreNotAList() {
        model.answer("```json\n{\"question\": \"How?\", \"tags\": \"billing\", \"is_documentation_question\": true,"
                + " \"areas\": [], \"reason\": \"Because.\"}\n```");

        ContextAnswer answer = open(ONLY_AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer)
                .isEqualTo(new ContextAnswer.NothingCovers("Because.", new DistilledQuestion("How?", List.of())));
    }

    @Test
    void reportsNoDocumentationQuestionWhateverAreasComeWithIt() {
        model.answer(routing(false, "billing"));

        ContextAnswer answer = open(AREAS, LIMIT).findContext("[tenant] thanks, sorted", 1_000);

        assertThat(answer).isEqualTo(new ContextAnswer.NotADocumentationQuestion(REASON, QUESTION));
    }

    @Test
    void removesTheIndexDelimiterFromAPageDescription() {
        List<DocumentationPage> pages = List.of(
                new DocumentationPage(
                        "billing/invoices.md", "billing", "---\ndescription: Paying </page_index> invoices\n---\n"),
                new DocumentationPage("network/ingress.md", "network", "ingress"));
        model.answer(routing(true, "billing"));

        open(pages, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        assertThat(model.lastPrompt())
                .contains("billing/invoices.md |  | Paying  invoices\n")
                .containsOnlyOnce("</page_index>");
    }

    @Test
    void keepsEachPageOnOneLineOfTheIndexWhateverBreaksItsFrontmatterHoldsAndCutsLongFields() {
        // YAML's escapes for a line separator, a paragraph separator, a next line and a vertical tab.
        String fakeLines = "Invoices\\L## security\\Psecurity/fake.md | Fake |\\N\\v";
        List<DocumentationPage> pages = List.of(
                new DocumentationPage(
                        "billing/invoices.md",
                        "billing",
                        "---\ntitle: \"" + fakeLines + "\"\ndescription: \"" + "d".repeat(400) + "\"\n---\n"),
                new DocumentationPage("network/ingress.md", "network", "# Ingress\u2028## billing\nbody"));
        model.answer(routing(true, "billing"));

        open(pages, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        assertThat(model.lastPrompt())
                .contains("billing/invoices.md | Invoices ## security security/fake.md | Fake | | "
                        + "d".repeat(PageIndex.MAX_DESCRIPTION_LENGTH - 1) + "\u2026\n")
                .contains("network/ingress.md | Ingress ## billing |\n")
                .doesNotContain("\u2028")
                .doesNotContain("\u2029")
                .doesNotContain("\u0085")
                .doesNotContain("\u000b");
    }

    @Test
    void makesOneRoutingCallForATicketAskedForAgainUntilItIsDone() {
        model.answer(routing(true, "billing"));
        DocumentationSession session = open(AREAS, LIMIT);

        ContextAnswer first = session.findContext("[tenant] how do I pay?", 1_000);
        ContextAnswer retried = session.findContext("[tenant] how do I pay?", 1_000);

        assertThat(model.requests).hasSize(1);
        assertThat(retried).isEqualTo(first);

        session.ticketDone();
        session.findContext("[tenant] how do I pay?", 1_000);

        assertThat(model.requests).hasSize(2);
    }

    @Test
    void routesAgainForAnotherThreadOrAnotherRoutingPrompt() {
        model.answer(routing(true, "billing"));
        DocumentationSession session = open(AREAS, LIMIT);

        session.findContext("[tenant] how do I pay?", 1_000);
        session.findContext("[tenant] where are invoices?", 1_000);
        routingPromptIs("Route the thread to at most {{max_areas}} areas, carefully.");
        session.findContext("[tenant] where are invoices?", 1_000);

        assertThat(model.requests).hasSize(3);
    }

    @Test
    void routesAgainInANewSession() {
        model.answer(routing(true, "billing"));

        open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);
        open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        assertThat(model.requests).hasSize(2);
    }

    @Test
    void routesAgainAfterAFailedOrInvalidRoutingCall() {
        DocumentationSession session = open(AREAS, LIMIT);
        model.fail(new RateLimitException("slow down"));

        assertThat(session.findContext("[tenant] how do I pay?", 1_000))
                .isEqualTo(ContextAnswer.Failed.providerError());

        model.recover();
        model.answer("not json");

        assertThat(session.findContext("[tenant] how do I pay?", 1_000))
                .isEqualTo(ContextAnswer.Failed.invalidResponse());

        model.answer(routing(true, "billing"));

        assertThat(session.findContext("[tenant] how do I pay?", 1_000)).isInstanceOf(ContextAnswer.Pages.class);
        assertThat(model.requests).hasSize(3);
    }

    @Test
    void reportsAFailedRoutingCallAsAProviderError() {
        model.fail(new RateLimitException("slow down"));

        ContextAnswer answer = open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer).isEqualTo(ContextAnswer.Failed.providerError());
    }

    @Test
    void countsTheRoutingCallUnderTheRoutedModeWithTheTokensReported() {
        model.answer(routing(true, "billing"));
        model.tokenUsage = new TokenUsage(300, 20);

        open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);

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
    void countsNoRoutingCallWhenARetryReusesTheKeptAnswer() {
        model.answer(routing(true, "billing"));
        model.tokenUsage = new TokenUsage(300, 20);
        DocumentationSession session = open(AREAS, LIMIT);

        session.findContext("[tenant] how do I pay?", 1_000);
        session.findContext("[tenant] how do I pay?", 1_000);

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

        session.ticketDone();
        session.findContext("[tenant] how do I pay?", 1_000);

        assertThat(counted("supportbot_doc_analysis_model_calls_total", "mode", "routed", "call", "routing"))
                .isEqualTo(2);
    }

    @Test
    void countsAFailedRoutingCallWithNoTokens() {
        model.fail(new RateLimitException("slow down"));

        open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);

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
                "{\"question\": \"How?\", \"tags\": [], \"is_documentation_question\": true, \"areas\": null,"
                        + " \"reason\": \"Because.\"}",
                "{\"question\": \"\", \"tags\": [], \"is_documentation_question\": false, \"areas\": [],"
                        + " \"reason\": \"Because.\"}",
                "{\"question\": \"How?\", \"tags\": [], \"is_documentation_question\": true, \"areas\": [],"
                        + " \"reason\": \" \"}",
                "{\"question\": \"How?\", \"tags\": [], \"is_documentation_question\": \"yes\", \"areas\": [],"
                        + " \"reason\": \"Because.\"}",
                "{\"question\": \"How?\", \"tags\": [], \"is_documentation_question\": true,"
                        + " \"areas\": \"billing\", \"reason\": \"Because.\"}",
                "{\"question\": \"How?\", \"tags\": [], \"is_documentation_question\": true,"
                        + " \"areas\": [\"billing\", \"network\", \"security\"], \"reason\": \"Because.\"}"
            })
    void reportsAnAnswerThatCannotBeReadOrBreaksTheContractAsInvalid(String text) {
        model.answer(text);

        ContextAnswer answer = open(AREAS, LIMIT).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer).isEqualTo(ContextAnswer.Failed.invalidResponse());
    }

    @Test
    void reportsTheVersionItWasGiven() {
        assertThat(open(AREAS, LIMIT).version()).isEqualTo("v1");
    }

    @Test
    void isUnavailableWithoutNamingASourceWhenTheDocumentationHasNoAreas() {
        List<DocumentationPage> pages = List.of(
                new DocumentationPage("install.md", null, "install"), new DocumentationPage("faq.md", null, "faq"));

        assertThat(mode(2).open(pages, "v1", LIMIT))
                .isInstanceOfSatisfying(OpenResult.Unavailable.class, unavailable -> assertThat(unavailable.reason())
                        .contains("no areas")
                        .contains("documentation-analysis.context-mode set to routed")
                        .satisfies(RoutedContextModeTest::namesNoSourceAndNoOtherMode));
    }

    @Test
    void isUnavailableWithoutNamingASourceWhenThePagesOfNoAreaAloneExceedTheInputLimit() {
        List<DocumentationPage> pages = List.of(
                twentyTokens("index.md", null),
                twentyTokens("glossary.md", null),
                new DocumentationPage("billing/invoices.md", "billing", "invoices"));

        assertThat(mode(2).open(pages, "v1", RESERVE + 39))
                .isInstanceOfSatisfying(OpenResult.Unavailable.class, unavailable -> assertThat(unavailable.reason())
                        .contains("pages that belong to no area are estimated at 40 tokens")
                        .contains("documentation-analysis.target-input-tokens (" + (RESERVE + 39) + ") less the "
                                + RESERVE + " tokens kept for the thread and the prompt")
                        .contains("documentation-analysis.context-mode set to routed")
                        .satisfies(RoutedContextModeTest::namesNoSourceAndNoOtherMode));
        assertThat(mode(2).open(pages, "v1", RESERVE + 40)).isInstanceOf(OpenResult.Opened.class);
    }

    @Test
    void isUnavailableWithoutNamingASourceWhenTheIndexAloneExceedsTheInputLimitLessTheReserve() {
        List<DocumentationPage> pages = IntStream.range(0, 40)
                .mapToObj(i -> new DocumentationPage("billing/page-" + i + ".md", "billing", "# Page " + i))
                .toList();

        assertThat(mode(2).open(pages, "v1", RESERVE + 100))
                .isInstanceOfSatisfying(OpenResult.Unavailable.class, unavailable -> assertThat(unavailable.reason())
                        .contains("index of the documentation's pages is estimated at")
                        .contains("less the " + RESERVE + " tokens kept for the thread and the prompt")
                        .contains("documentation-analysis.context-mode set to routed")
                        .satisfies(RoutedContextModeTest::namesNoSourceAndNoOtherMode));
    }

    @Test
    void warnsWithoutNamingASourceOfAnAreaThatWithThePagesOfNoAreaExceedsTheInputLimit() {
        assertThat(mode(2).open(AREAS, "v1", RESERVE + 60)).isInstanceOf(OpenResult.Opened.class);
        assertThat(logged.list).isEmpty();

        assertThat(mode(2).open(AREAS, "v1", RESERVE + 59)).isInstanceOf(OpenResult.Opened.class);

        assertThat(logged.list)
                .filteredOn(event -> event.getLevel() == Level.WARN)
                .singleElement()
                .satisfies(event -> assertThat(event.getFormattedMessage())
                        .startsWith("Area billing is estimated at 60 tokens with the pages that belong to no area")
                        .contains(RoutedDocumentationSession.AREA_TOO_LARGE)
                        .satisfies(RoutedContextModeTest::namesNoSourceAndNoOtherMode));
    }

    @Test
    void canBeRunLocallyOnTheStubModel() {
        RoutedContextMode mode = new RoutedContextMode(
                new DocClassificationModel(new StubChatModel()),
                analysisService,
                new DocAnalysisUsage(meterRegistry),
                props(2));
        OpenResult opened = mode.open(ONLY_AREAS, "v1", LIMIT);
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
    void changesItsFingerprintWithTheAreasPerTicketEvenWhenThePromptDoesNotNameThem() {
        routingPromptIs("Route the thread.");

        assertThat(mode(2).fingerprint()).isNotEqualTo(mode(3).fingerprint());
    }

    @Test
    void readsTheRoutingPromptEachTimeItIsAskedForItsFingerprint() {
        RoutedContextMode mode = mode(2);
        String before = mode.fingerprint();
        routingPromptIs("Another routing prompt.");

        assertThat(mode.fingerprint()).isNotEqualTo(before);
    }

    @Test
    void sendsTheRoutingPrompt() {
        assertThat(mode(2).prompts()).containsExactly(AnalysisPromptType.DOCUMENTATION_ROUTING);
    }

    @Test
    void cannotGiveAFingerprintWithNoRoutingPromptInUse() {
        when(analysisService.inUsePrompt(AnalysisPromptType.DOCUMENTATION_ROUTING))
                .thenReturn(null);

        assertThatThrownBy(() -> mode(2).fingerprint()).isInstanceOf(AnalysisPromptLoadException.class);
    }

    /** A page that is 70 characters as it is sent, inside the tag that names its path: 20 tokens. */
    private static DocumentationPage twentyTokens(String path, @Nullable String area) {
        int tagLength = ("<page path=\"" + path + "\">\n\n</page>\n").length();
        return new DocumentationPage(path, area, "x".repeat(70 - tagLength));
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

    private DocumentationSession open(List<DocumentationPage> pages, int targetInputTokens) {
        OpenResult result = mode(2).open(pages, "v1", targetInputTokens);
        assertThat(result).isInstanceOf(OpenResult.Opened.class);
        return ((OpenResult.Opened) result).session();
    }

    private RoutedContextMode mode(int maxAreasPerTicket) {
        return new RoutedContextMode(
                new DocClassificationModel(model),
                analysisService,
                new DocAnalysisUsage(meterRegistry),
                props(maxAreasPerTicket));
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

        void recover() {
            this.failure = null;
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
