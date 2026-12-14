package com.coreeng.supportbot.docanalysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.coreeng.supportbot.summary.SummaryTestFixtures;
import com.coreeng.supportbot.ticket.TicketId;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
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
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MICROS);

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
        SummaryTestFixtures.clear(jdbcTemplate, CHANNEL);
    }

    @Test
    void readsBackASavedResult() {
        TicketId ticket = closedTicket("ts-result");
        DocAnalysis.Result result = result(ticket, DocClassification.INCORRECT);

        repository.saveResult(result);

        assertThat(repository.findByTicketId(ticket)).contains(result);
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

    private TicketId closedTicket(String ts) {
        return new TicketId(SummaryTestFixtures.insertTicket(
                jdbcTemplate, CHANNEL, ts, LocalDateTime.parse("2026-03-11T09:00:00"), "closed", null));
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
