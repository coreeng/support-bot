package com.coreeng.supportbot.docanalysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.coreeng.supportbot.summary.SummaryTestFixtures;
import com.coreeng.supportbot.ticket.TicketId;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

@SpringJUnitConfig(DocAnalysisRepositoryPostgresTest.TestConfig.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@EnabledIf("localDatabaseEnabled")
class DocAnalysisRepositoryPostgresTest {

    private static final String CHANNEL = "C-DOC-ANALYSIS-TEST";
    private static final String PROMPT_ID = "prompt-doc-analysis-test";
    private static final String OTHER_CHANNEL = "C-DOC-ANALYSIS-OTHER";
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MICROS);
    private static final LocalDate FROM = LocalDate.parse("2026-03-09");
    private static final LocalDate TO = LocalDate.parse("2026-03-22");
    private static final Instant FAILED_BEFORE = NOW.minus(Duration.ofHours(24));
    private static final int MAX_ATTEMPTS = 3;

    private final DocAnalysisRepository repository;
    private final JdbcTemplate jdbcTemplate;

    DocAnalysisRepositoryPostgresTest(DocAnalysisRepository repository, JdbcTemplate jdbcTemplate) {
        this.repository = repository;
        this.jdbcTemplate = jdbcTemplate;
    }

    static boolean localDatabaseEnabled() {
        return Boolean.getBoolean("docker") || "true".equals(System.getenv("SUPPORTBOT_USE_LOCAL_DB"));
    }

    @BeforeEach
    @AfterEach
    void clearFixtures() {
        SummaryTestFixtures.clear(jdbcTemplate, CHANNEL, OTHER_CHANNEL);
    }

    @Test
    void readsBackASavedResult() {
        TicketId ticket = closedTicket("ts-result");
        DocAnalysis.Result result = result(ticket, DocClassification.INCORRECT);

        repository.saveResult(result);

        assertThat(repository.findByTicketId(ticket)).contains(result);
    }

    @Test
    void readsBackWhereAMissingAnswerBelongs() {
        TicketId ticket = closedTicket("ts-gap");
        DocAnalysis.Result result = missing(ticket, "pipelines/caching.md", "Caching build dependencies");

        repository.saveResult(result);

        assertThat(repository.findByTicketId(ticket)).contains(result);
    }

    @Test
    void readsBackAMissingAnswerThatNeedsANewPage() {
        TicketId ticket = closedTicket("ts-gap-new-page");
        DocAnalysis.Result result = missing(ticket, null, "Caching build dependencies");

        repository.saveResult(result);

        assertThat(repository.findByTicketId(ticket)).contains(result);
    }

    @Test
    void refusesAGapOnAResultThatIsNotMissing() {
        TicketId ticket = closedTicket("ts-gap-not-missing");
        repository.saveResult(result(ticket, DocClassification.CORRECT));

        assertThatThrownBy(() -> jdbcTemplate.update(
                        "UPDATE doc_analysis SET gap_page = 'pipelines/caching.md' WHERE ticket_id = ?", ticket.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void refusesAGapOnAFailedAttempt() {
        TicketId ticket = closedTicket("ts-gap-failed");
        repository.saveFailedAttempt(new DocAnalysis.FailedAttempt(ticket, PROMPT_ID, NOW, "undetermined", 1, true));

        assertThatThrownBy(() -> jdbcTemplate.update(
                        "UPDATE doc_analysis SET gap_title = 'Caching' WHERE ticket_id = ?", ticket.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aFailedAttemptClearsTheGapOfAnEarlierResult() {
        TicketId ticket = closedTicket("ts-gap-then-failed");
        repository.saveResult(missing(ticket, "pipelines/caching.md", "Caching build dependencies"));
        var attempt = new DocAnalysis.FailedAttempt(ticket, "newer-prompt", NOW, "provider_error", 1, true);

        repository.saveFailedAttempt(attempt);

        assertThat(repository.findByTicketId(ticket)).contains(attempt);
    }

    @Test
    void readsBackASavedFailedAttempt() {
        TicketId ticket = closedTicket("ts-failed");
        var attempt = new DocAnalysis.FailedAttempt(ticket, PROMPT_ID, NOW, "quote_not_found", 2, true);

        repository.saveFailedAttempt(attempt);

        assertThat(repository.findByTicketId(ticket)).contains(attempt);
    }

    @Test
    void readsBackAFailedAttemptThatCannotBeRetried() {
        TicketId ticket = closedTicket("ts-failed-final");
        var attempt = new DocAnalysis.FailedAttempt(ticket, PROMPT_ID, NOW, "context_too_large", 1, false);

        repository.saveFailedAttempt(attempt);

        assertThat(repository.findByTicketId(ticket)).contains(attempt);
    }

    @Test
    void refusesAFailedAttemptWithoutRetryable() {
        TicketId ticket = closedTicket("ts-failed-no-retryable");

        assertThatThrownBy(() -> jdbcTemplate.update(
                        "INSERT INTO doc_analysis (ticket_id, prompt_id, failed_at, failure_reason, attempts)"
                                + " VALUES (?, ?, now(), 'undetermined', 1)",
                        ticket.id(),
                        PROMPT_ID))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void refusesAResultWithRetryable() {
        TicketId ticket = closedTicket("ts-result-retryable");
        repository.saveResult(result(ticket, DocClassification.CORRECT));

        assertThatThrownBy(() -> jdbcTemplate.update(
                        "UPDATE doc_analysis SET retryable = true WHERE ticket_id = ?", ticket.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void refusesAResultWithoutADocsVersion() {
        TicketId ticket = closedTicket("ts-result-no-docs-version");
        repository.saveResult(result(ticket, DocClassification.CORRECT));

        assertThatThrownBy(() -> jdbcTemplate.update(
                        "UPDATE doc_analysis SET docs_version = NULL WHERE ticket_id = ?", ticket.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void refusesAResultWithoutAQuestion() {
        TicketId ticket = closedTicket("ts-result-no-question");
        repository.saveResult(result(ticket, DocClassification.MISSING));

        assertThatThrownBy(() ->
                        jdbcTemplate.update("UPDATE doc_analysis SET question = NULL WHERE ticket_id = ?", ticket.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void storesAResultWithABlankQuestion() {
        TicketId ticket = closedTicket("ts-result-blank-question");
        jdbcTemplate.update(
                "INSERT INTO doc_analysis (ticket_id, prompt_id, classification, source, docs_version, question,"
                        + " rationale, model, analysed_at) VALUES (?, ?, 'not_applicable', 'github', '3f2c1a9', '',"
                        + " 'The thread asks nothing.', 'test-model', now())",
                ticket.id(),
                PROMPT_ID);

        assertThat(repository.findByTicketId(ticket))
                .get()
                .isInstanceOfSatisfying(DocAnalysis.Result.class, result -> assertThat(result.question())
                        .isEmpty());
    }

    @Test
    void refusesANegativeAttemptCount() {
        TicketId ticket = closedTicket("ts-result-negative-attempts");
        repository.saveResult(result(ticket, DocClassification.CORRECT));

        assertThatThrownBy(() ->
                        jdbcTemplate.update("UPDATE doc_analysis SET attempts = -1 WHERE ticket_id = ?", ticket.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void refusesAFailedAttemptWithNoAttempts() {
        TicketId ticket = closedTicket("ts-failed-no-attempts");

        assertThatThrownBy(() -> jdbcTemplate.update(
                        "INSERT INTO doc_analysis (ticket_id, prompt_id, failed_at, failure_reason, attempts, retryable)"
                                + " VALUES (?, ?, now(), 'undetermined', 0, true)",
                        ticket.id(),
                        PROMPT_ID))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void refusesAFailedAttemptWithAResultColumn() {
        TicketId ticket = closedTicket("ts-failed-with-model");
        repository.saveFailedAttempt(new DocAnalysis.FailedAttempt(ticket, PROMPT_ID, NOW, "undetermined", 1, true));

        assertThatThrownBy(() -> jdbcTemplate.update(
                        "UPDATE doc_analysis SET model = 'test-model' WHERE ticket_id = ?", ticket.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aFailedAttemptReplacesAnEarlierResult() {
        TicketId ticket = closedTicket("ts-result-then-failed");
        repository.saveResult(result(ticket, DocClassification.CORRECT));
        var attempt = new DocAnalysis.FailedAttempt(ticket, "newer-prompt", NOW, "provider_error", 1, true);

        repository.saveFailedAttempt(attempt);

        assertThat(repository.findByTicketId(ticket)).contains(attempt);
    }

    @Test
    void aResultReplacesAnEarlierFailedAttempt() {
        TicketId ticket = closedTicket("ts-failed-then-result");
        repository.saveFailedAttempt(new DocAnalysis.FailedAttempt(ticket, PROMPT_ID, NOW, "undetermined", 1, true));
        DocAnalysis.Result result = result(ticket, DocClassification.MISSING);

        repository.saveResult(result);

        assertThat(repository.findByTicketId(ticket)).contains(result);
    }

    @Test
    void deletingTheTicketDeletesItsRow() {
        TicketId ticket = closedTicket("ts-result-ticket-deleted");
        repository.saveResult(result(ticket, DocClassification.CORRECT));

        jdbcTemplate.update("DELETE FROM ticket WHERE id = ?", ticket.id());

        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM doc_analysis WHERE ticket_id = ?", Integer.class, ticket.id()))
                .isZero();
    }

    @Test
    void findsNothingForATicketWithNoRow() {
        assertThat(repository.findByTicketId(closedTicket("ts-none"))).isEmpty();
    }

    @Test
    void aTicketWithNoRowIsDue() {
        TicketId ticket = closedTicket("ts-due-no-row", "2026-03-10T09:00:00");

        assertThat(due()).containsExactly(ticket);
    }

    @Test
    void aResultUnderTheCurrentPromptIsNotDueAndOneUnderAnotherIs() {
        TicketId current = closedTicket("ts-due-current", "2026-03-10T09:00:00");
        TicketId stale = closedTicket("ts-due-stale", "2026-03-11T09:00:00");
        repository.saveResult(result(current, DocClassification.CORRECT));
        repository.saveResult(withPromptId(result(stale, DocClassification.CORRECT), "older-prompt"));

        assertThat(due()).containsExactly(stale);
    }

    @Test
    void aFailureInsideTheRetryDelayIsNotDue() {
        TicketId ticket = closedTicket("ts-due-recent-failure", "2026-03-10T09:00:00");
        failed(ticket, PROMPT_ID, FAILED_BEFORE.plus(Duration.ofHours(1)), 1);

        assertThat(due()).isEmpty();
    }

    @Test
    void aFailurePastTheRetryDelayWithAttemptsLeftIsDue() {
        TicketId ticket = closedTicket("ts-due-old-failure", "2026-03-10T09:00:00");
        failed(ticket, PROMPT_ID, FAILED_BEFORE.minus(Duration.ofHours(1)), MAX_ATTEMPTS - 1);

        assertThat(due()).containsExactly(ticket);
    }

    @Test
    void aTicketOutOfAttemptsIsNotDueUntilThePromptIdChanges() {
        TicketId current = closedTicket("ts-due-out-current", "2026-03-10T09:00:00");
        TicketId older = closedTicket("ts-due-out-older", "2026-03-11T09:00:00");
        failed(current, PROMPT_ID, FAILED_BEFORE.minus(Duration.ofDays(3)), MAX_ATTEMPTS);
        failed(older, "older-prompt", FAILED_BEFORE.minus(Duration.ofDays(3)), MAX_ATTEMPTS);

        assertThat(due()).containsExactly(older);
    }

    @Test
    void aFailureThatCannotBeRetriedIsNotDueUntilThePromptIdChanges() {
        TicketId current = closedTicket("ts-due-final-current", "2026-03-10T09:00:00");
        TicketId older = closedTicket("ts-due-final-older", "2026-03-11T09:00:00");
        failedForGood(current, PROMPT_ID);
        failedForGood(older, "older-prompt");

        assertThat(due()).containsExactly(older);
    }

    @Test
    void raisingMaxAttemptsMakesARetryableFailureDueButNotOneThatCannotBeRetried() {
        TicketId outOfAttempts = closedTicket("ts-due-raised-retryable", "2026-03-10T09:00:00");
        TicketId cannotBeRetried = closedTicket("ts-due-raised-final", "2026-03-11T09:00:00");
        failed(outOfAttempts, PROMPT_ID, FAILED_BEFORE.minus(Duration.ofDays(3)), MAX_ATTEMPTS);
        failedForGood(cannotBeRetried, PROMPT_ID);

        assertThat(due(MAX_ATTEMPTS + 5)).containsExactly(outOfAttempts);
    }

    @Test
    void onlyClosedTicketsRaisedInTheWindowInTheGivenChannelsAreDueOldestFirst() {
        TicketId last = closedTicket("ts-due-last-day", "2026-03-22T23:59:00");
        TicketId first = closedTicket("ts-due-first-day", "2026-03-09T00:00:00");
        closedTicket("ts-due-after", "2026-03-23T00:00:00");
        closedTicket("ts-due-before", "2026-03-08T23:59:00");
        SummaryTestFixtures.insertTicket(
                jdbcTemplate, CHANNEL, "ts-due-open", LocalDateTime.parse("2026-03-10T09:00:00"), "opened", null);
        SummaryTestFixtures.insertTicket(
                jdbcTemplate,
                OTHER_CHANNEL,
                "ts-due-other-channel",
                LocalDateTime.parse("2026-03-10T09:00:00"),
                "closed",
                null);

        assertThat(due()).containsExactly(first, last);
    }

    @Test
    void findsTheWindowsClosedTicketsWithTheirRowsWhateverThePromptIdOldestFirst() {
        TicketId last = closedTicket("ts-window-last-day", "2026-03-22T23:59:00");
        TicketId first = closedTicket("ts-window-first-day", "2026-03-09T00:00:00");
        TicketId stale = closedTicket("ts-window-stale", "2026-03-12T09:00:00");
        closedTicket("ts-window-after", "2026-03-23T00:00:00");
        SummaryTestFixtures.insertTicket(
                jdbcTemplate, CHANNEL, "ts-window-open", LocalDateTime.parse("2026-03-10T09:00:00"), "opened", null);
        SummaryTestFixtures.insertTicket(
                jdbcTemplate,
                OTHER_CHANNEL,
                "ts-window-other-channel",
                LocalDateTime.parse("2026-03-10T09:00:00"),
                "closed",
                null);
        DocAnalysis.Result result = result(first, DocClassification.MISSING);
        repository.saveResult(result);
        var attempt = new DocAnalysis.FailedAttempt(stale, "older-prompt", NOW, "undetermined", 1, true);
        repository.saveFailedAttempt(attempt);

        assertThat(repository.findWindow(FROM, TO, List.of(CHANNEL)))
                .containsExactly(
                        new WindowTicket(
                                first, CHANNEL, "ts-window-first-day", Instant.parse("2026-03-09T00:00:00Z"), result),
                        new WindowTicket(
                                stale, CHANNEL, "ts-window-stale", Instant.parse("2026-03-12T09:00:00Z"), attempt),
                        new WindowTicket(
                                last, CHANNEL, "ts-window-last-day", Instant.parse("2026-03-22T23:59:00Z"), null));
    }

    @Test
    void countsResultsAndFailuresSavedSinceTheGivenTime() {
        Instant later = NOW.plus(Duration.ofDays(30));
        Instant since = later.minus(Duration.ofHours(24));
        TicketId recentResult = closedTicket("ts-count-result", "2026-03-10T09:00:00");
        TicketId recentFailure = closedTicket("ts-count-failure", "2026-03-10T10:00:00");
        TicketId olderResult = closedTicket("ts-count-older", "2026-03-10T11:00:00");
        repository.saveResult(analysedAt(result(recentResult, DocClassification.MISSING), since));
        failed(recentFailure, PROMPT_ID, later, 1);
        repository.saveResult(analysedAt(result(olderResult, DocClassification.MISSING), since.minusSeconds(1)));

        assertThat(repository.countAttemptedSince(since)).isEqualTo(2);
    }

    @Test
    void givesBackOneAttemptOnlyToTheGivenTicketsFailuresWithTheGivenReasons() {
        TicketId providerError = closedTicket("ts-give-back-error", "2026-03-10T09:00:00");
        TicketId providerRejected = closedTicket("ts-give-back-rejected", "2026-03-10T10:00:00");
        TicketId firstAttempt = closedTicket("ts-give-back-first", "2026-03-10T11:00:00");
        TicketId otherReason = closedTicket("ts-give-back-other-reason", "2026-03-10T12:00:00");
        TicketId notGiven = closedTicket("ts-give-back-not-given", "2026-03-10T13:00:00");
        TicketId withResult = closedTicket("ts-give-back-result", "2026-03-10T14:00:00");
        DocAnalysis.FailedAttempt errorAttempt =
                new DocAnalysis.FailedAttempt(providerError, PROMPT_ID, NOW, "provider_error", 2, true);
        DocAnalysis.FailedAttempt rejectedAttempt =
                new DocAnalysis.FailedAttempt(providerRejected, PROMPT_ID, NOW, "provider_rejected", 3, true);
        DocAnalysis.FailedAttempt first =
                new DocAnalysis.FailedAttempt(firstAttempt, PROMPT_ID, NOW, "provider_error", 1, true);
        DocAnalysis.FailedAttempt other =
                new DocAnalysis.FailedAttempt(otherReason, PROMPT_ID, NOW, "undetermined", 2, true);
        DocAnalysis.FailedAttempt notGivenAttempt =
                new DocAnalysis.FailedAttempt(notGiven, PROMPT_ID, NOW, "provider_error", 2, true);
        List.of(errorAttempt, rejectedAttempt, first, other, notGivenAttempt).forEach(repository::saveFailedAttempt);
        DocAnalysis.Result result = result(withResult, DocClassification.CORRECT);
        repository.saveResult(result);

        repository.giveBackAttempts(
                List.of(providerError, providerRejected, firstAttempt, otherReason, withResult),
                List.of("provider_error", "provider_rejected"));

        assertThat(repository.findByTicketId(providerError))
                .contains(new DocAnalysis.FailedAttempt(providerError, PROMPT_ID, NOW, "provider_error", 1, true));
        assertThat(repository.findByTicketId(providerRejected))
                .contains(
                        new DocAnalysis.FailedAttempt(providerRejected, PROMPT_ID, NOW, "provider_rejected", 2, true));
        assertThat(repository.findByTicketId(firstAttempt)).contains(first);
        assertThat(repository.findByTicketId(otherReason)).contains(other);
        assertThat(repository.findByTicketId(notGiven)).contains(notGivenAttempt);
        assertThat(repository.findByTicketId(withResult)).isPresent();
    }

    private List<TicketId> due() {
        return due(MAX_ATTEMPTS);
    }

    private List<TicketId> due(int maxAttempts) {
        return repository.findDue(FROM, TO, List.of(CHANNEL), PROMPT_ID, FAILED_BEFORE, maxAttempts).stream()
                .map(TicketToClassify::ticketId)
                .toList();
    }

    private void failedForGood(TicketId ticket, String promptId) {
        repository.saveFailedAttempt(new DocAnalysis.FailedAttempt(
                ticket, promptId, FAILED_BEFORE.minus(Duration.ofDays(3)), "context_too_large", 1, false));
    }

    private void failed(TicketId ticket, String promptId, Instant failedAt, int attempts) {
        repository.saveFailedAttempt(
                new DocAnalysis.FailedAttempt(ticket, promptId, failedAt, "undetermined", attempts, true));
    }

    private static DocAnalysis.Result withPromptId(DocAnalysis.Result result, String promptId) {
        return new DocAnalysis.Result(
                result.ticketId(),
                promptId,
                result.classification(),
                result.source(),
                result.docsVersion(),
                result.question(),
                result.answerSummary(),
                result.tags(),
                result.productAreas(),
                result.docPaths(),
                result.gapPage(),
                result.gapTitle(),
                result.evidenceQuote(),
                result.rationale(),
                result.model(),
                result.analysedAt());
    }

    private static DocAnalysis.Result analysedAt(DocAnalysis.Result result, Instant analysedAt) {
        return new DocAnalysis.Result(
                result.ticketId(),
                result.promptId(),
                result.classification(),
                result.source(),
                result.docsVersion(),
                result.question(),
                result.answerSummary(),
                result.tags(),
                result.productAreas(),
                result.docPaths(),
                result.gapPage(),
                result.gapTitle(),
                result.evidenceQuote(),
                result.rationale(),
                result.model(),
                analysedAt);
    }

    private TicketId closedTicket(String ts, String raisedAt) {
        return new TicketId(SummaryTestFixtures.insertTicket(
                jdbcTemplate, CHANNEL, ts, LocalDateTime.parse(raisedAt), "closed", null));
    }

    private TicketId closedTicket(String ts) {
        return new TicketId(SummaryTestFixtures.insertTicket(
                jdbcTemplate, CHANNEL, ts, LocalDateTime.parse("2026-03-11T09:00:00"), "closed", null));
    }

    private static DocAnalysis.Result missing(TicketId ticket, @Nullable String gapPage, String gapTitle) {
        return new DocAnalysis.Result(
                ticket,
                PROMPT_ID,
                DocClassification.MISSING,
                "github",
                "3f2c1a9",
                "How do I cache build dependencies?",
                null,
                List.of("build-cache"),
                List.of("pipelines"),
                List.of("pipelines/caching.md"),
                gapPage,
                gapTitle,
                null,
                "No page says how to cache dependencies.",
                "test-model",
                NOW);
    }

    private static DocAnalysis.Result result(TicketId ticket, DocClassification classification) {
        return new DocAnalysis.Result(
                ticket,
                PROMPT_ID,
                classification,
                "github",
                "3f2c1a9",
                "How do I cache build dependencies?",
                "Support said caching is not available.",
                List.of("build-cache", "pipelines"),
                List.of("pipelines"),
                List.of("pipelines/caching.md"),
                null,
                null,
                "Dependencies are cached between runs.",
                "The page documents caching, which contradicts support's answer.",
                "test-model",
                NOW);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class TestConfig {
        @Bean
        DataSource dataSource() {
            String url = System.getProperty("supportbot.localDb.url", "jdbc:postgresql://localhost:5432/postgres");
            String username = System.getProperty("supportbot.localDb.user", "postgres");
            String password = System.getProperty("supportbot.localDb.password", "postgres");
            return new DriverManagerDataSource(url, username, password);
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        DSLContext dslContext(DataSource dataSource) {
            return DSL.using(new TransactionAwareDataSourceProxy(dataSource), SQLDialect.POSTGRES);
        }

        @Bean
        DocAnalysisRepository docAnalysisRepository(DSLContext dslContext) {
            return new JdbcDocAnalysisRepository(dslContext);
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }
    }
}
