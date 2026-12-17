package com.coreeng.supportbot.issuelink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;

import com.coreeng.supportbot.summary.SummaryTestFixtures;
import com.coreeng.supportbot.ticket.TicketId;
import com.coreeng.supportbot.ticket.TicketStatus;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

@Slf4j
@SpringJUnitConfig(JdbcIssueLinkRepositoryPostgresTest.TestConfig.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@EnabledIf("localDatabaseEnabled")
class JdbcIssueLinkRepositoryPostgresTest {
    private static final String CHANNEL = "C_ISSUE_LINK_REPO_TEST";
    private static final LocalDateTime RAISED = LocalDateTime.of(2001, 1, 8, 10, 0);

    private final IssueLinkRepository repository;
    private final JdbcTemplate jdbcTemplate;
    private final List<Long> ticketIds = new ArrayList<>();
    private final String issueA = "https://github.com/org/repo/issues/" + uniqueNumber();
    private final String issueB = "https://example.com/browse/KEY-" + uniqueNumber();

    JdbcIssueLinkRepositoryPostgresTest(IssueLinkRepository repository, JdbcTemplate jdbcTemplate) {
        this.repository = repository;
        this.jdbcTemplate = jdbcTemplate;
    }

    static boolean localDatabaseEnabled() {
        return Boolean.getBoolean("docker") || "true".equals(System.getenv("SUPPORTBOT_USE_LOCAL_DB"));
    }

    /** Best effort: each ticket is removed on its own, and the issues last, so one failure doesn't leak the rest. */
    @AfterEach
    void cleanUp() {
        try {
            ticketIds.forEach(this::deleteTicket);
        } finally {
            try {
                jdbcTemplate.update(
                        "DELETE FROM ticket_issue_link WHERE issue_id IN (SELECT id FROM issue WHERE url IN (?, ?))",
                        issueA,
                        issueB);
                jdbcTemplate.update("DELETE FROM issue WHERE url IN (?, ?)", issueA, issueB);
            } catch (RuntimeException e) {
                log.warn("Could not delete the test issues", e);
            }
        }
    }

    private void deleteTicket(long id) {
        try {
            List<Long> queryIds = jdbcTemplate.queryForList("SELECT query_id FROM ticket WHERE id = ?", Long.class, id);
            jdbcTemplate.update("DELETE FROM ticket_issue_link WHERE ticket_id = ?", id);
            jdbcTemplate.update("DELETE FROM escalation WHERE ticket_id = ?", id);
            jdbcTemplate.update("DELETE FROM ticket WHERE id = ?", id);
            queryIds.forEach(queryId -> jdbcTemplate.update("DELETE FROM query WHERE id = ?", queryId));
        } catch (RuntimeException e) {
            log.warn("Could not delete test ticket {}", id, e);
        }
    }

    @Test
    void ticketsLinkedToOneUrlShareOneIssueThatOutlivesItsLinks() {
        TicketId first = insertTicket("opened", "team-a");
        TicketId second = insertTicket("opened", "team-b");

        repository.replace(first, ImmutableSet.of(issueA));
        repository.replace(second, ImmutableSet.of(issueA));

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM issue WHERE url = ?", Long.class, issueA))
                .isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(DISTINCT issue_id) FROM ticket_issue_link WHERE ticket_id IN (?, ?)",
                        Long.class,
                        first.id(),
                        second.id()))
                .isEqualTo(1L);

        repository.replace(first, ImmutableSet.of());
        repository.replace(second, ImmutableSet.of());

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM issue WHERE url = ?", Long.class, issueA))
                .isEqualTo(1L);
        assertThat(repository.listIssues(null, null))
                .noneMatch(i -> i.issue().url().equals(issueA));
    }

    @Test
    void replaceAddsAndRemovesLinksAndReportsOnlyTheAddedOnes() {
        TicketId ticket = insertTicket("opened", "team-a");

        assertThat(repository.replace(ticket, ImmutableSet.of(issueA))).containsExactly(issueA);
        assertThat(repository.replace(ticket, ImmutableSet.of(issueA, issueB))).containsExactly(issueB);
        assertThat(repository.findByTicketId(ticket)).containsExactlyInAnyOrder(issueA, issueB);

        assertThat(repository.replace(ticket, ImmutableSet.of(issueB))).isEmpty();
        assertThat(repository.findByTicketId(ticket)).containsExactly(issueB);

        assertThat(repository.replace(ticket, ImmutableSet.of())).isEmpty();
        assertThat(repository.findByTicketId(ticket)).isEmpty();
    }

    @Test
    void linksSavedTogetherComeBackInTheOrderTheyWereGiven() {
        TicketId ticket = insertTicket("opened", "team-a");

        // issueB sorts first by URL, so only the time each link was saved puts issueA first.
        repository.replace(ticket, ImmutableSet.of(issueA, issueB));

        assertThat(repository.findByTicketId(ticket)).containsExactly(issueA, issueB);
        assertThat(repository.findByTicketIds(List.of(ticket)).get(ticket)).containsExactly(issueA, issueB);
    }

    @Test
    void findByTicketIdsReturnsOnlyTicketsWithLinks() {
        TicketId linked = insertTicket("opened", "team-a");
        TicketId unlinked = insertTicket("opened", "team-a");
        repository.replace(linked, ImmutableSet.of(issueA));

        assertThat(repository.findByTicketIds(List.of(linked, unlinked)))
                .containsOnlyKeys(linked)
                .containsEntry(linked, ImmutableList.of(issueA));
        assertThat(repository.findByTicketIds(List.of())).isEmpty();
    }

    @Test
    void listIssuesGroupsTicketsByIssue() {
        TicketId first = insertTicket("closed", "team-a");
        TicketId second = insertTicket("opened", "team-b");
        repository.replace(first, ImmutableSet.of(issueA, issueB));
        repository.replace(second, ImmutableSet.of(issueA));

        List<LinkedIssue> ours = repository.listIssues(null, null).stream()
                .filter(i -> i.issue().url().equals(issueA) || i.issue().url().equals(issueB))
                .toList();

        assertThat(ours).hasSize(2);
        LinkedIssue shared = ours.stream()
                .filter(i -> i.issue().url().equals(issueA))
                .findFirst()
                .orElseThrow();
        assertThat(shared.issue().label()).startsWith("org/repo#");
        assertThat(shared.tickets())
                .extracting(
                        LinkedIssue.LinkedTicket::id, LinkedIssue.LinkedTicket::status, LinkedIssue.LinkedTicket::team)
                .containsExactly(
                        tuple(first, TicketStatus.closed, "team-a"), tuple(second, TicketStatus.opened, "team-b"));
        assertThat(shared.tickets())
                .allSatisfy(t -> assertThat(t.linkedAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES)));
    }

    @Test
    void listIssuesKeepsOnlyLinksMadeWithinTheDates() {
        TicketId recent = insertTicket("opened", "team-a");
        TicketId old = insertTicket("opened", "team-a");
        repository.replace(recent, ImmutableSet.of(issueA));
        repository.replace(old, ImmutableSet.of(issueA, issueB));
        jdbcTemplate.update(
                "UPDATE ticket_issue_link SET created_at = '2020-01-15T12:00:00Z' WHERE ticket_id = ?", old.id());

        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        List<LinkedIssue> recentOnly = repository.listIssues(today.minusDays(7), today).stream()
                .filter(i -> i.issue().url().equals(issueA) || i.issue().url().equals(issueB))
                .toList();
        assertThat(recentOnly).singleElement().satisfies(issue -> {
            assertThat(issue.issue().url()).isEqualTo(issueA);
            assertThat(issue.tickets()).extracting(LinkedIssue.LinkedTicket::id).containsExactly(recent);
        });

        List<LinkedIssue> thatDay =
                repository.listIssues(LocalDate.parse("2020-01-15"), LocalDate.parse("2020-01-15")).stream()
                        .filter(i -> i.issue().url().equals(issueA)
                                || i.issue().url().equals(issueB))
                        .toList();
        assertThat(thatDay).hasSize(2).allSatisfy(issue -> assertThat(issue.tickets())
                .extracting(LinkedIssue.LinkedTicket::id)
                .containsExactly(old));
    }

    @Test
    void listIssuesShowsTheTeamsEachTicketWasEscalatedTo() {
        TicketId escalated = insertTicket("opened", "team-a");
        TicketId notEscalated = insertTicket("opened", "team-b");
        insertEscalation(escalated, "escalation-b", "resolved");
        insertEscalation(escalated, "escalation-a", "opened");
        insertEscalation(escalated, "escalation-a", "resolved");
        repository.replace(escalated, ImmutableSet.of(issueA));
        repository.replace(notEscalated, ImmutableSet.of(issueA));

        LinkedIssue issue = repository.listIssues(null, null).stream()
                .filter(i -> i.issue().url().equals(issueA))
                .findFirst()
                .orElseThrow();

        assertThat(issue.tickets())
                .extracting(LinkedIssue.LinkedTicket::id, LinkedIssue.LinkedTicket::escalatedTo)
                .containsExactly(
                        tuple(escalated, ImmutableList.of("escalation-a", "escalation-b")),
                        tuple(notEscalated, ImmutableList.of()));
    }

    @Test
    void linksAreDeletedWithTheirTicket() {
        TicketId ticket = insertTicket("opened", null);
        repository.replace(ticket, ImmutableSet.of(issueA));

        Long queryId = jdbcTemplate.queryForObject("SELECT query_id FROM ticket WHERE id = ?", Long.class, ticket.id());
        jdbcTemplate.update("DELETE FROM ticket WHERE id = ?", ticket.id());
        jdbcTemplate.update("DELETE FROM query WHERE id = ?", queryId);
        ticketIds.remove(Long.valueOf(ticket.id()));

        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM ticket_issue_link WHERE ticket_id = ?", Long.class, ticket.id()))
                .isZero();
    }

    private TicketId insertTicket(String status, @org.jspecify.annotations.Nullable String team) {
        long id = SummaryTestFixtures.insertTicket(
                jdbcTemplate,
                CHANNEL,
                "978912000." + UUID.randomUUID().toString().substring(0, 6),
                RAISED,
                status,
                team);
        ticketIds.add(id);
        return new TicketId(id);
    }

    private void insertEscalation(TicketId ticket, String team, String status) {
        jdbcTemplate.update(
                "INSERT INTO escalation (ticket_id, status, team) VALUES (?, ?::escalation_status, ?)",
                ticket.id(),
                status,
                team);
    }

    private static long uniqueNumber() {
        return Math.abs(UUID.randomUUID().getMostSignificantBits() % 1_000_000_000L);
    }

    @Configuration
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
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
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
        JdbcIssueLinkRepository jdbcIssueLinkRepository(DSLContext dslContext) {
            return new JdbcIssueLinkRepository(dslContext);
        }
    }
}
