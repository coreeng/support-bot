package com.coreeng.supportbot.docanalysis.contextmode;

import static org.assertj.core.api.Assertions.assertThat;

import com.coreeng.supportbot.docanalysis.ContextAnswer;
import com.coreeng.supportbot.docanalysis.DocumentationPage;
import com.coreeng.supportbot.docanalysis.DocumentationSession;
import com.coreeng.supportbot.docanalysis.OpenResult;
import java.util.List;
import org.junit.jupiter.api.Test;

class WholeContextModeTest {

    // Inside its tag, <page path="a.md"> to </page>, a page of this text is 35 characters: ten tokens.
    private static final String TEN_TOKENS = "x".repeat(7);
    private static final int ROOMY = 20_000;

    private final ContextMode mode = new WholeContextMode();

    @Test
    void returnsEveryPageInTheOrderGivenWithEachAreaOnce() {
        List<DocumentationPage> pages = List.of(
                new DocumentationPage("network/ingress.md", "network", "ingress"),
                new DocumentationPage("billing/invoices/overdue.md", "billing", "overdue"),
                new DocumentationPage("index.md", null, "welcome"),
                new DocumentationPage("billing/refunds.md", "billing", "refunds"));

        ContextAnswer answer = open(pages, ROOMY).findContext("[tenant] how do I pay?", 1_000);

        assertThat(answer).isInstanceOfSatisfying(ContextAnswer.Pages.class, whole -> {
            assertThat(whole.pages()).containsExactlyElementsOf(pages);
            assertThat(whole.areasSupplied()).containsExactly("billing", "network");
            assertThat(whole.areasNotSupplied()).isEmpty();
            assertThat(whole.question()).isNull();
        });
    }

    @Test
    void suppliesNoAreaWhenNoPageHasOne() {
        List<DocumentationPage> pages = List.of(
                new DocumentationPage("faq.md", null, "faq"), new DocumentationPage("install.md", null, "install"));

        ContextAnswer answer = open(pages, ROOMY).findContext("[tenant] how do I install it?", 1_000);

        assertThat(answer).isInstanceOfSatisfying(ContextAnswer.Pages.class, whole -> {
            assertThat(whole.pages()).containsExactlyElementsOf(pages);
            assertThat(whole.areasSupplied()).isEmpty();
        });
    }

    @Test
    void givesEveryThreadTheSameAnswer() {
        DocumentationSession session = open(
                List.of(new DocumentationPage("b.md", null, "b"), new DocumentationPage("a.md", null, "a")), ROOMY);

        ContextAnswer first = session.findContext("[tenant] how do I deploy?", 1_000);
        ContextAnswer second = session.findContext("[tenant] what is a tenant?", 1_000);

        assertThat(second).isEqualTo(first);
    }

    @Test
    void failsWhenThePagesExceedTheBudgetSoThatALaterAttemptCanTryAgain() {
        DocumentationSession session = open(twentyTokensOfPages(), ROOMY);

        assertThat(session.findContext("[tenant] question", 20)).isInstanceOf(ContextAnswer.Pages.class);
        assertThat(session.findContext("[tenant] question", 19))
                .isEqualTo(new ContextAnswer.Failed(ContextAnswer.Failed.CONTEXT_TOO_LARGE, true));
    }

    @Test
    void isUnavailableWithoutNamingASourceWhenTheDocumentationLeavesLessThanTheReserve() {
        assertThat(mode.open(twentyTokensOfPages(), "v1", 10_019))
                .isInstanceOfSatisfying(OpenResult.Unavailable.class, unavailable -> assertThat(unavailable.reason())
                        .contains("estimated at 20 tokens")
                        .contains(
                                "documentation-analysis.target-input-tokens (10019) less the 10000 tokens kept for the"
                                        + " thread and the prompt")
                        .contains("documentation-analysis.context-mode set to whole")
                        .doesNotContainIgnoringCase("github")
                        .doesNotContainIgnoringCase("repositor")
                        .doesNotContainIgnoringCase("folder"));
        assertThat(mode.open(twentyTokensOfPages(), "v1", 10_020)).isInstanceOf(OpenResult.Opened.class);
    }

    @Test
    void isUnavailableWhenTheInputLimitIsNoMoreThanTheReserve() {
        assertThat(mode.open(twentyTokensOfPages(), "v1", 1_000)).isInstanceOf(OpenResult.Unavailable.class);
    }

    @Test
    void answersATicketWhoseThreadAndPromptTakeTheWholeReserveOnceItHasOpened() {
        int targetInputTokens = 10_020;
        DocumentationSession session = open(twentyTokensOfPages(), targetInputTokens);

        ContextAnswer answer = session.findContext(
                "[tenant] question", targetInputTokens - WholeContextMode.THREAD_AND_PROMPT_RESERVE);

        assertThat(answer).isInstanceOf(ContextAnswer.Pages.class);
    }

    @Test
    void reportsTheVersionItWasGiven() {
        assertThat(open(List.of(new DocumentationPage("a.md", null, "a")), ROOMY)
                        .version())
                .isEqualTo("v1");
    }

    @Test
    void isSelectedByWholeAndHasNoSettingsOrPromptsToFingerprint() {
        assertThat(mode.label()).isEqualTo("whole");
        assertThat(mode.fingerprint()).isEmpty();
        assertThat(mode.prompts()).isEmpty();
    }

    private DocumentationSession open(List<DocumentationPage> pages, int targetInputTokens) {
        OpenResult result = mode.open(pages, "v1", targetInputTokens);
        assertThat(result).isInstanceOf(OpenResult.Opened.class);
        return ((OpenResult.Opened) result).session();
    }

    private static List<DocumentationPage> twentyTokensOfPages() {
        return List.of(
                new DocumentationPage("a.md", null, TEN_TOKENS), new DocumentationPage("b.md", null, TEN_TOKENS));
    }
}
