package com.coreeng.supportbot.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.coreeng.supportbot.dashboard.DashboardData.EscalationAckPercentiles;
import com.coreeng.supportbot.dashboard.DashboardData.TeamScorecard;
import com.coreeng.supportbot.summary.SummaryTestFixtures;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/** Escalation acknowledgement dashboard SQL against Postgres; fixtures sit in a fixed week in January 2001. */
@SpringJUnitConfig(JdbcDashboardRepositoryEscalationAckPostgresTest.TestConfig.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@EnabledIf("localDatabaseEnabled")
class JdbcDashboardRepositoryEscalationAckPostgresTest {
    private static final String CHANNEL = "C_DASH_ACK_TEST";
    private static final String TEAM_A = "dash-ack-team-a";
    private static final String TEAM_B = "dash-ack-team-b";
    private static final LocalDate FROM = LocalDate.of(2001, 1, 8);
    private static final LocalDate TO = LocalDate.of(2001, 1, 12);
    private static final double HOUR = 3600.0;

    private final JdbcDashboardRepository repository;
    private final JdbcTemplate jdbcTemplate;
    private final List<Long> ticketIds = new ArrayList<>();
    private final List<Long> escalationIds = new ArrayList<>();

    JdbcDashboardRepositoryEscalationAckPostgresTest(JdbcDashboardRepository repository, JdbcTemplate jdbcTemplate) {
        this.repository = repository;
        this.jdbcTemplate = jdbcTemplate;
    }

    static boolean localDatabaseEnabled() {
        return Boolean.getBoolean("docker") || "true".equals(System.getenv("SUPPORTBOT_USE_LOCAL_DB"));
    }

    @BeforeEach
    void seed() {
        // Day 1: escalated after 1h, acknowledged after 1h, resolved 3h after that.
        long t1 = insertTicket(at(8, 9), at(8, 15));
        insertEscalation(t1, TEAM_A, "manual", at(8, 10), at(8, 14), at(8, 11));

        // Day 2: escalated after 1h and acknowledged after 3h, still open.
        long t2 = insertTicket(at(9, 9), null);
        insertEscalation(t2, TEAM_A, "manual", at(9, 10), null, at(9, 13));

        // Day 2: escalated after 3h, not acknowledged yet.
        long t3 = insertTicket(at(9, 9), null);
        insertEscalation(t3, TEAM_B, "manual", at(9, 12), null, null);

        // Day 2: a bot escalation, even with an acknowledgement, never counts.
        long t4 = insertTicket(at(9, 9), null);
        insertEscalation(t4, TEAM_B, "bot", at(9, 10), null, at(9, 11));
    }

    @AfterEach
    void cleanUp() {
        escalationIds.forEach(id -> {
            jdbcTemplate.update("DELETE FROM escalation_log WHERE escalation_id = ?", id);
            jdbcTemplate.update("DELETE FROM escalation WHERE id = ?", id);
        });
        ticketIds.forEach(id -> {
            Long queryId = jdbcTemplate.queryForObject("SELECT query_id FROM ticket WHERE id = ?", Long.class, id);
            jdbcTemplate.update("DELETE FROM ticket_log WHERE ticket_id = ?", id);
            jdbcTemplate.update("DELETE FROM ticket WHERE id = ?", id);
            jdbcTemplate.update("DELETE FROM query WHERE id = ?", queryId);
        });
    }

    @Test
    void viewExposesSourceAndAckTime() {
        List<String> sources = jdbcTemplate.queryForList(
                "SELECT source FROM aggregated_escalation_data WHERE escalation_id = ?",
                String.class,
                escalationIds.getFirst());
        Timestamp ack = jdbcTemplate.queryForObject(
                "SELECT ack_ts FROM aggregated_escalation_data WHERE escalation_id = ?",
                Timestamp.class,
                escalationIds.getFirst());

        assertThat(sources).containsExactly("manual");
        assertThat(ack).isEqualTo(utc(at(8, 11)));
    }

    @Test
    void ackPercentilesCoverManualEscalationsOnly() {
        EscalationAckPercentiles result = repository.getEscalationAckPercentiles(FROM, TO);

        assertThat(result.total()).isEqualTo(3);
        assertThat(result.acknowledged()).isEqualTo(2);
        assertThat(result.resolvedWithoutAck()).isZero();
        assertThat(result.p50()).isCloseTo(2 * HOUR, within(1.0));
        assertThat(result.p90()).isCloseTo(2.8 * HOUR, within(1.0));
    }

    @Test
    void ackBeforeTheEscalationOpenedIsIgnored() {
        long t5 = insertTicket(at(10, 9), null);
        insertEscalation(t5, TEAM_A, "manual", at(10, 12), null, at(10, 11));

        EscalationAckPercentiles result = repository.getEscalationAckPercentiles(FROM, TO);

        assertThat(result.total()).isEqualTo(4);
        assertThat(result.acknowledged()).isEqualTo(2);
    }

    @Test
    void resolvedEscalationsWithNoAckAreCountedSeparately() {
        long t5 = insertTicket(at(10, 9), at(10, 15));
        insertEscalation(t5, TEAM_B, "manual", at(10, 10), at(10, 14), null);
        long t6 = insertTicket(at(10, 9), at(10, 15));
        insertEscalation(t6, TEAM_B, "bot", at(10, 10), at(10, 14), null);

        EscalationAckPercentiles result = repository.getEscalationAckPercentiles(FROM, TO);

        // The bot escalation is not counted; an open, unacknowledged one is not resolved yet.
        assertThat(result.total()).isEqualTo(4);
        assertThat(result.acknowledged()).isEqualTo(2);
        assertThat(result.resolvedWithoutAck()).isEqualTo(1);
    }

    @Test
    void escalationsNotTrackedForAcknowledgementAreLeftOut() {
        long t5 = insertTicket(at(10, 9), at(10, 15));
        insertEscalation(t5, TEAM_B, "manual", at(10, 10), at(10, 14), null);
        untrack(escalationIds.getLast());
        long t6 = insertTicket(at(10, 9), null);
        insertEscalation(t6, TEAM_A, "manual", at(10, 10), null, null);
        untrack(escalationIds.getLast());

        EscalationAckPercentiles result = repository.getEscalationAckPercentiles(FROM, TO);
        TeamScorecard teamA = repository.getEscalationTeamScorecard(FROM, TO).stream()
                .filter(s -> s.team().equals(TEAM_A))
                .findFirst()
                .orElseThrow();

        // Same as without them: neither counts as unacknowledged or as resolved without an ack.
        assertThat(result.total()).isEqualTo(3);
        assertThat(result.resolvedWithoutAck()).isZero();
        assertThat(teamA.acknowledgedPct()).isEqualTo(1.0);
    }

    @Test
    void ackPercentilesAreZeroWhenNothingIsInTheWindow() {
        LocalDate day = LocalDate.of(2001, 2, 5);

        EscalationAckPercentiles result = repository.getEscalationAckPercentiles(day, day);

        assertThat(result).isEqualTo(new EscalationAckPercentiles(0, 0, 0, 0.0, 0.0, 0, 0.0, 0.0));
    }

    @Test
    void ackToResolvedCoversEscalationsThatWereAcknowledgedAndResolved() {
        EscalationAckPercentiles result = repository.getEscalationAckPercentiles(FROM, TO);

        // Only day 1's escalation has both: acknowledged at 11:00, resolved at 14:00.
        assertThat(result.resolvedAfterAck()).isEqualTo(1);
        assertThat(result.ackToResolvedP50()).isCloseTo(3 * HOUR, within(1.0));
        assertThat(result.ackToResolvedP90()).isCloseTo(3 * HOUR, within(1.0));
    }

    @Test
    void ackToResolvedLeavesOutAnAckAfterTheEscalationWasResolved() {
        // Resolved at 12:00, the ticket's last activity; the acknowledgement is recorded at 13:00.
        long t5 = insertTicket(at(10, 9), at(10, 12));
        insertEscalation(t5, TEAM_A, "manual", at(10, 10), at(10, 12), at(10, 13));

        EscalationAckPercentiles result = repository.getEscalationAckPercentiles(FROM, TO);

        assertThat(result.acknowledged()).isEqualTo(3);
        assertThat(result.resolvedAfterAck()).isEqualTo(1);
    }

    @Test
    void anEscalationWithNoMessageAfterItsReactionAckEndsAtTheAck() {
        // The ticket's last message is at 09:00, before the escalation opens at 10:00. It is acknowledged by reaction
        // at 11:00, which is not a message, and nobody writes again; resolving at 12:00 logs the close at 09:00.
        long t5 = insertTicket(at(10, 9), at(10, 9));
        insertEscalation(t5, TEAM_A, "manual", at(10, 10), at(10, 12), at(10, 11));

        EscalationAckPercentiles acks = repository.getEscalationAckPercentiles(FROM, TO, TEAM_A);
        TeamScorecard teamA = repository.getEscalationTeamScorecard(FROM, TO).stream()
                .filter(s -> s.team().equals(TEAM_A))
                .findFirst()
                .orElseThrow();

        // Counted at 0 next to day 1's 3h, not left out; it took 1h to resolve, next to day 1's 4h.
        assertThat(acks.resolvedAfterAck()).isEqualTo(2);
        assertThat(acks.ackToResolvedP50()).isCloseTo(1.5 * HOUR, within(1.0));
        assertThat(teamA.resolutionP50()).isCloseTo(2.5 * HOUR, within(1.0));
    }

    @Test
    void aMessageBetweenOpeningAndAReactionAckStillEndsTheEscalationAtTheAck() {
        // Escalated at 10:00, a message at 10:30 is the ticket's last, acknowledged by reaction at 11:00.
        long t5 = insertTicket(at(10, 9), LocalDateTime.of(2001, 1, 10, 10, 30));
        insertEscalation(t5, TEAM_A, "manual", at(10, 10), at(10, 12), at(10, 11));

        EscalationAckPercentiles acks = repository.getEscalationAckPercentiles(FROM, TO, TEAM_A);
        TeamScorecard teamA = repository.getEscalationTeamScorecard(FROM, TO).stream()
                .filter(s -> s.team().equals(TEAM_A))
                .findFirst()
                .orElseThrow();

        assertThat(acks.resolvedAfterAck()).isEqualTo(2);
        assertThat(acks.ackToResolvedP50()).isCloseTo(1.5 * HOUR, within(1.0));
        assertThat(teamA.resolutionP50()).isCloseTo(2.5 * HOUR, within(1.0));
    }

    @Test
    void scorecardCarriesAckColumnsPerReceivingTeam() {
        List<TeamScorecard> result = repository.getEscalationTeamScorecard(FROM, TO);

        TeamScorecard teamA =
                result.stream().filter(s -> s.team().equals(TEAM_A)).findFirst().orElseThrow();
        TeamScorecard teamB =
                result.stream().filter(s -> s.team().equals(TEAM_B)).findFirst().orElseThrow();

        assertThat(teamA.ackP50()).isCloseTo(2 * HOUR, within(1.0));
        assertThat(teamA.ackP90()).isCloseTo(2.8 * HOUR, within(1.0));
        assertThat(teamA.acknowledgedPct()).isEqualTo(1.0);
        // Team B's only manual escalation is unacknowledged; its bot escalation's ack is not counted.
        assertThat(teamB.escalations()).isEqualTo(2);
        assertThat(teamB.ackP50()).isNull();
        assertThat(teamB.acknowledgedPct()).isEqualTo(0.0);
    }

    @Test
    void scorecardAckShareIsNullForATeamWithOnlyBotEscalations() {
        long t5 = insertTicket(at(10, 9), null);
        insertEscalation(t5, "dash-ack-team-bot", "bot", at(10, 10), null, null);

        TeamScorecard botOnly = repository.getEscalationTeamScorecard(FROM, TO).stream()
                .filter(s -> s.team().equals("dash-ack-team-bot"))
                .findFirst()
                .orElseThrow();

        assertThat(botOnly.acknowledgedPct()).isNull();
        assertThat(botOnly.ackP50()).isNull();
    }

    @Test
    void ackPercentilesForATeamUseItsEscalationsOnly() {
        EscalationAckPercentiles teamA = repository.getEscalationAckPercentiles(FROM, TO, TEAM_A);
        EscalationAckPercentiles teamB = repository.getEscalationAckPercentiles(FROM, TO, TEAM_B);

        assertThat(teamA.total()).isEqualTo(2);
        assertThat(teamA.acknowledged()).isEqualTo(2);
        assertThat(teamA.resolvedAfterAck()).isEqualTo(1);
        // Team B's only manual escalation is unacknowledged; its bot escalation is not counted.
        assertThat(teamB.total()).isEqualTo(1);
        assertThat(teamB.acknowledged()).isZero();
        assertThat(teamB.resolvedAfterAck()).isZero();
    }

    private static LocalDateTime at(int dayOfJanuary2001, int hour) {
        return LocalDateTime.of(2001, 1, dayOfJanuary2001, hour, 0);
    }

    private static Timestamp utc(LocalDateTime time) {
        return Timestamp.from(time.toInstant(ZoneOffset.UTC));
    }

    private long insertTicket(LocalDateTime openedAt, @Nullable LocalDateTime closedAt) {
        long id = SummaryTestFixtures.insertTicket(
                jdbcTemplate,
                CHANNEL,
                "978912000." + UUID.randomUUID().toString().substring(0, 6),
                openedAt,
                closedAt != null ? "closed" : "opened",
                null);
        ticketIds.add(id);
        jdbcTemplate.update(
                "INSERT INTO ticket_log (ticket_id, event, date) VALUES (?, 'opened'::ticket_event_type, ?)",
                id,
                utc(openedAt));
        if (closedAt != null) {
            jdbcTemplate.update(
                    "INSERT INTO ticket_log (ticket_id, event, date) VALUES (?, 'closed'::ticket_event_type, ?)",
                    id,
                    utc(closedAt));
        }
        return id;
    }

    private void insertEscalation(
            long ticketId,
            String team,
            String source,
            LocalDateTime openedAt,
            @Nullable LocalDateTime resolvedAt,
            @Nullable LocalDateTime acknowledgedAt) {
        Long id = jdbcTemplate.queryForObject(
                """
                INSERT INTO escalation (ticket_id, channel_id, status, team, source, acknowledged_at)
                VALUES (?, ?, ?::escalation_status, ?, ?, ?) RETURNING id
                """,
                Long.class,
                ticketId,
                CHANNEL,
                resolvedAt != null ? "resolved" : "opened",
                team,
                source,
                acknowledgedAt != null ? utc(acknowledgedAt) : null);
        if (id == null) {
            throw new IllegalStateException("escalation insert returned no id");
        }
        escalationIds.add(id);
        jdbcTemplate.update(
                "INSERT INTO escalation_log (escalation_id, event, date) VALUES (?, 'opened', ?)", id, utc(openedAt));
        if (resolvedAt != null) {
            jdbcTemplate.update(
                    "INSERT INTO escalation_log (escalation_id, event, date) VALUES (?, 'resolved', ?)",
                    id,
                    utc(resolvedAt));
        }
    }

    private void untrack(long escalationId) {
        jdbcTemplate.update("UPDATE escalation SET ack_tracked = false WHERE id = ?", escalationId);
    }

    @Configuration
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
        JdbcDashboardRepository jdbcDashboardRepository(DSLContext dslContext) {
            return new JdbcDashboardRepository(dslContext);
        }
    }
}
