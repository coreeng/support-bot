package com.coreeng.supportbot.docanalysis;

import static com.coreeng.supportbot.docanalysis.StubDocumentationSource.page;
import static com.coreeng.supportbot.docanalysis.StubDocumentationSource.question;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ContextAnswerTest {

    @Test
    void keepsTheOrderTheAreasWereChosenInWhateverTheOrderOfThePages() {
        ContextAnswer.Pages answer = new ContextAnswer.Pages(
                List.of(
                        page("deploy/a.md", "deploy", "a"),
                        page("index.md", null, "root"),
                        page("network/b.md", "network", "b")),
                List.of("network", "deploy"),
                List.of("storage"),
                List.of(),
                List.of(),
                null);

        assertThat(answer.areasSupplied()).containsExactly("network", "deploy");
    }

    @Test
    void acceptsRootPagesOutsideAnySuppliedArea() {
        ContextAnswer.Pages answer = new ContextAnswer.Pages(
                List.of(page("index.md", null, "root"), page("deploy/a.md", "deploy", "a")),
                List.of("deploy"),
                List.of(),
                List.of(),
                List.of(),
                null);

        assertThat(answer.pages()).hasSize(2);
    }

    @Test
    void rejectsASuppliedAreaWithoutPages() {
        assertThatThrownBy(() -> new ContextAnswer.Pages(
                        List.of(page("deploy/a.md", "deploy", "a")),
                        List.of("deploy", "network"),
                        List.of(),
                        List.of(),
                        List.of(),
                        null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("areasSupplied");
    }

    @Test
    void rejectsAPageFromAnAreaNotListedAsSupplied() {
        assertThatThrownBy(() -> new ContextAnswer.Pages(
                        List.of(page("deploy/a.md", "deploy", "a"), page("network/b.md", "network", "b")),
                        List.of("deploy"),
                        List.of(),
                        List.of(),
                        List.of(),
                        null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("areasSupplied");
    }

    @Test
    void rejectsAnAreaSuppliedTwice() {
        assertThatThrownBy(() -> new ContextAnswer.Pages(
                        List.of(page("deploy/a.md", "deploy", "a")),
                        List.of("deploy", "deploy"),
                        List.of(),
                        List.of(),
                        List.of(),
                        null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("repeat");
    }

    @Test
    void rejectsAnAreaThatIsBothSuppliedAndNotSupplied() {
        assertThatThrownBy(() -> new ContextAnswer.Pages(
                        List.of(page("deploy/a.md", "deploy", "a")),
                        List.of("deploy"),
                        List.of("deploy"),
                        List.of(),
                        List.of(),
                        null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("both");
    }

    @Test
    void keepsTheOrderTheModeChoseTheAreasIn() {
        ContextAnswer.Pages answer = new ContextAnswer.Pages(
                List.of(page("deploy/a.md", "deploy", "a"), page("network/b.md", "network", "b")),
                List.of("deploy", "network"),
                List.of(),
                List.of(),
                List.of("network", "deploy"),
                null);

        assertThat(answer.areasChosen()).containsExactly("network", "deploy");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {"' ' | blank", "deploy,deploy | repeat", "network | not supplied"})
    void rejectsAChosenAreaThatIsBlankRepeatedOrNotSupplied(String chosen, String message) {
        assertThatThrownBy(() -> new ContextAnswer.Pages(
                        List.of(page("deploy/a.md", "deploy", "a")),
                        List.of("deploy"),
                        List.of("network"),
                        List.of(),
                        List.of(chosen.split(",")),
                        null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(message);
    }

    @Test
    void rejectsAPageNotSuppliedThatIsAlsoSupplied() {
        assertThatThrownBy(() -> new ContextAnswer.Pages(
                        List.of(page("a.md", null, "a")),
                        List.of(),
                        List.of(),
                        List.of("b.md", "a.md"),
                        List.of(),
                        null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("a.md");
    }

    @Test
    void rejectsAPageNotSuppliedTwice() {
        assertThatThrownBy(() -> new ContextAnswer.Pages(
                        List.of(page("a.md", null, "a")),
                        List.of(),
                        List.of(),
                        List.of("b.md", "b.md"),
                        List.of(),
                        null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("repeat");
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "a\".md", "a<b.md", "a\nb.md"})
    void rejectsAPageNotSuppliedThatCannotBeAPageId(String id) {
        assertThatThrownBy(() -> new ContextAnswer.Pages(
                        List.of(page("a.md", null, "a")), List.of(), List.of(), List.of(id), List.of(), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pagesNotSupplied");
    }

    @Test
    void countsTheListOfPagesNotSuppliedWithThePageText() {
        ContextAnswer.Pages answer = new ContextAnswer.Pages(
                List.of(page("a.md", null, "x".repeat(35))),
                List.of(),
                List.of(),
                List.of("bb.md", "cc.md"),
                List.of(),
                null);

        assertThat(answer.pagesNotSuppliedText()).isEqualTo("bb.md\ncc.md");
        assertThat(answer.estimatedTokens()).isEqualTo(10 + 4);
    }

    @Test
    void estimatesThePageTextAtThreeAndAHalfCharactersATokenRoundingUp() {
        ContextAnswer.Pages answer = StubDocumentationSource.pages(
                page("a.md", null, "x".repeat(350)), page("b.md", null, "y".repeat(8)), page("c.md", null, ""));

        assertThat(answer.estimatedTokens()).isEqualTo(100 + 3);
    }

    @Test
    void rejectsPagesWithoutAPage() {
        assertThatThrownBy(() -> new ContextAnswer.Pages(List.of(), List.of(), List.of(), List.of(), List.of(), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("NothingCovers");
    }

    @Test
    void rejectsTwoPagesWithTheSameId() {
        assertThatThrownBy(() -> StubDocumentationSource.pages(page("a.md", null, "1"), page("a.md", null, "2")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("a.md");
    }

    @Test
    void copiesItsLists() {
        List<DocumentationPage> pages = new ArrayList<>(List.of(page("a.md", null, "a")));
        ContextAnswer.Pages answer = new ContextAnswer.Pages(pages, List.of(), List.of(), List.of(), List.of(), null);

        pages.add(page("b.md", null, "b"));

        assertThat(answer.pages()).hasSize(1);
    }

    @Test
    void answersThatEndATicketNeedAReason() {
        DistilledQuestion distilled = question("Is the platform down?", "outage");

        assertThatThrownBy(() -> new ContextAnswer.NotADocumentationQuestion(" ", distilled))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ContextAnswer.NothingCovers("", distilled))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @SuppressWarnings("NullAway")
    void answersThatEndATicketNeedTheQuestion() {
        assertThatThrownBy(() -> new ContextAnswer.NotADocumentationQuestion("an outage", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ContextAnswer.NothingCovers("no area covers it", null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void aDistilledQuestionMustNotBeBlank() {
        assertThatThrownBy(() -> question("  ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sharesTheCodesThatTheRunCountsAcrossSources() {
        assertThat(ContextAnswer.Failed.providerError()).isEqualTo(new ContextAnswer.Failed("provider_error", true));
        assertThat(ContextAnswer.Failed.invalidResponse())
                .isEqualTo(new ContextAnswer.Failed("invalid_response", true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Area_Too_Large", "area too large", "1st_failure", "the model said: no"})
    void aFailureCodeIsNeverFreeText(String code) {
        assertThatThrownBy(() -> new ContextAnswer.Failed(code, true)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"a\".md", "a<b.md", "a>b.md", "a\nb.md", "a\tb.md", "a\u0000b.md", " "})
    void aPageIdMustBeSafeToSendAsAnAttribute(String id) {
        assertThatThrownBy(() -> page(id, null, "text")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anUnavailableSourceSaysWhy() {
        assertThatThrownBy(() -> new OpenResult.Unavailable(" ")).isInstanceOf(IllegalArgumentException.class);
    }
}
