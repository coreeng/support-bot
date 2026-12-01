package com.coreeng.supportbot.docanalysis.contextmode;

import static org.assertj.core.api.Assertions.assertThat;

import com.coreeng.supportbot.docanalysis.ContextAnswer;
import com.coreeng.supportbot.docanalysis.DocumentationPage;
import com.coreeng.supportbot.docanalysis.DocumentationSession;
import com.coreeng.supportbot.docanalysis.OpenResult;
import com.coreeng.supportbot.docanalysis.TokenEstimator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class Bm25ContextModeTest {

    private static final String KEYS = "To rotate a deploy key, a tenant opens the console.";

    /**
     * For the thread {@code alpha beta gamma}: c/first.md ranks first, b/second.md second and
     * a/third.md third; d/unrelated.md does not match. Dashes pad the second page without adding terms.
     */
    private static final List<DocumentationPage> RANKED = List.of(
            new DocumentationPage("c/first.md", "c", "alpha beta gamma"),
            new DocumentationPage("b/second.md", "b", "alpha beta " + "-".repeat(100)),
            new DocumentationPage("a/third.md", "a", "alpha"),
            new DocumentationPage("d/unrelated.md", "d", "unrelated"));

    private final ContextMode mode = new Bm25ContextMode();

    @Test
    void sendsThePageThatSharesTheThreadsRareTerms() {
        List<DocumentationPage> pages = List.of(
                new DocumentationPage("access/keys.md", "access", KEYS),
                new DocumentationPage("billing/invoices.md", "billing", "A tenant pays an invoice each month."),
                new DocumentationPage("network/ingress.md", "network", "A tenant routes traffic with ingress rules."));
        int budget = notSuppliedReserve("access/keys.md", "billing/invoices.md", "network/ingress.md")
                + TokenEstimator.estimate(KEYS);

        ContextAnswer answer = open(pages)
                .findContext("[tenant] As a tenant, how do I rotate my deploy key?\n[support] Ask a tenant", budget);

        assertThat(answer).isInstanceOfSatisfying(ContextAnswer.Pages.class, chosen -> {
            assertThat(chosen.pages()).extracting(DocumentationPage::id).containsExactly("access/keys.md");
            assertThat(chosen.areasSupplied()).containsExactly("access");
            assertThat(chosen.areasNotSupplied()).containsExactly("billing", "network");
            assertThat(chosen.pagesNotSupplied()).containsExactly("billing/invoices.md", "network/ingress.md");
            assertThat(chosen.areasChosen()).isEmpty();
            assertThat(chosen.question()).isNull();
        });
    }

    @Test
    void returnsTheMatchingPagesInIdOrderAndTheirAreasBestRankedFirst() {
        ContextAnswer answer = open(RANKED).findContext("[tenant] alpha beta gamma", 1_000);

        assertThat(answer).isInstanceOfSatisfying(ContextAnswer.Pages.class, chosen -> {
            assertThat(chosen.pages())
                    .extracting(DocumentationPage::id)
                    .containsExactly("a/third.md", "b/second.md", "c/first.md");
            assertThat(chosen.areasSupplied()).containsExactly("c", "b", "a");
            assertThat(chosen.areasNotSupplied()).containsExactly("d");
            assertThat(chosen.pagesNotSupplied()).containsExactly("d/unrelated.md");
            assertThat(chosen.areasChosen()).isEmpty();
        });
    }

    @Test
    void fillsTheBudgetInRankOrderSkippingAPageThatNoLongerFits() {
        int budget = notSuppliedReserve("a/third.md", "b/second.md", "c/first.md", "d/unrelated.md")
                + TokenEstimator.estimate("alpha beta gamma")
                + TokenEstimator.estimate("alpha")
                + 1;

        ContextAnswer answer = open(RANKED).findContext("[tenant] alpha beta gamma", budget);

        assertThat(answer).isInstanceOfSatisfying(ContextAnswer.Pages.class, chosen -> {
            assertThat(chosen.pages()).extracting(DocumentationPage::id).containsExactly("a/third.md", "c/first.md");
            assertThat(chosen.areasSupplied()).containsExactly("c", "a");
            assertThat(chosen.pagesNotSupplied()).containsExactly("b/second.md", "d/unrelated.md");
            assertThat(chosen.estimatedTokens()).isLessThanOrEqualTo(budget);
        });
    }

    @Test
    void skipsATopRankedPageLargerThanTheBudgetAndFailsWhenNoMatchingPageFits() {
        DocumentationSession session = open(RANKED);
        int reserve = notSuppliedReserve("a/third.md", "b/second.md", "c/first.md", "d/unrelated.md");

        assertThat(session.findContext("[tenant] beta", reserve + TokenEstimator.estimate("alpha beta gamma")))
                .isInstanceOfSatisfying(ContextAnswer.Pages.class, chosen -> assertThat(chosen.pages())
                        .extracting(DocumentationPage::id)
                        .containsExactly("c/first.md"));
        assertThat(session.findContext("[tenant] beta", reserve + 1))
                .isEqualTo(new ContextAnswer.Failed(ContextAnswer.Failed.CONTEXT_TOO_LARGE, false));
    }

    @Test
    void failsAndIsNotRetriedWhenNoPageSharesATermWithTheThreadBeyondItsRoleLabels() {
        List<DocumentationPage> pages = List.of(
                new DocumentationPage("a/tenant.md", "a", "Every tenant gets support from a bot."),
                new DocumentationPage("b/other.md", "b", "Another tenant page."));

        ContextAnswer answer =
                open(pages).findContext("[tenant] zebra quokka\n[support] the\n[bot] Ticket created", 1_000);

        assertThat(answer).isEqualTo(new ContextAnswer.Failed(Bm25DocumentationSession.NO_MATCHING_PAGE, false));
    }

    @Test
    void searchesWithAThreadHoldingMoreDistinctTermsThanAQueryMayHaveAndKeepsTheRarest() {
        String words = IntStream.range(0, 2_000).mapToObj(i -> "w" + i).collect(Collectors.joining(" "));
        List<DocumentationPage> pages = List.of(
                new DocumentationPage("x/words.md", "x", words),
                new DocumentationPage("y/words.md", "y", words),
                new DocumentationPage("z/zebra.md", "z", "zebra"));

        ContextAnswer answer = open(pages).findContext("[tenant] " + words + " zebra", 100_000);

        assertThat(answer).isInstanceOfSatisfying(ContextAnswer.Pages.class, chosen -> assertThat(chosen.pages())
                .extracting(DocumentationPage::id)
                .contains("z/zebra.md"));
    }

    @Test
    void reportsTheVersionItWasGiven() {
        assertThat(open(RANKED).version()).isEqualTo("v1");
    }

    @Test
    void isSelectedByBm25AndFingerprintsItsRanking() {
        assertThat(mode.label()).isEqualTo("bm25");
        assertThat(mode.fingerprint()).isEqualTo(Bm25DocumentationSession.RANKING);
    }

    @Test
    void isTheOnlyModeRegisteredWhenBm25IsNamed() {
        new ApplicationContextRunner()
                .withUserConfiguration(WholeContextMode.class, RoutedContextMode.class, Bm25ContextMode.class)
                .withPropertyValues(
                        "llm.provider=vertex",
                        "documentation-analysis.enabled=true",
                        "documentation-analysis.context-mode=bm25")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ContextMode.class).label()).isEqualTo("bm25");
                });
    }

    private DocumentationSession open(List<DocumentationPage> pages) {
        OpenResult result = mode.open(pages, "v1", 1_000);
        assertThat(result).isInstanceOf(OpenResult.Opened.class);
        return ((OpenResult.Opened) result).session();
    }

    private static int notSuppliedReserve(String... ids) {
        return TokenEstimator.estimate(String.join("\n", ids));
    }
}
