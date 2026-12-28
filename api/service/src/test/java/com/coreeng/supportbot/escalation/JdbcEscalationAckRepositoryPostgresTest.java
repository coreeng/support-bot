package com.coreeng.supportbot.escalation;

import static org.assertj.core.api.Assertions.assertThat;

import com.coreeng.supportbot.config.EscalationAckProps;
import com.coreeng.supportbot.escalation.EscalationAckRepository.AckCandidate;
import com.coreeng.supportbot.slack.MessageRef;
import com.coreeng.supportbot.slack.MessageTs;
import com.coreeng.supportbot.summary.SummaryTestFixtures;
import com.coreeng.supportbot.ticket.TicketId;
import com.google.common.collect.ImmutableList;
import java.sql.Timestamp;
import java.time.Instant;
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

@SpringJUnitConfig(JdbcEscalationAckRepositoryPostgresTest.TestConfig.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@EnabledIf("localDatabaseEnabled")
class JdbcEscalationAckRepositoryPostgresTest {
    private static final String CHANNEL = "C_ACK_REPO_TEST";
    private static final String OTHER_CHANNEL = "C_ACK_REPO_OTHER";
    private static final String TEAM = "ack-repo-team";
    private static final LocalDateTime OPENED = LocalDateTime.of(2001, 1, 8, 10, 0);

    private final EscalationAckRepository repository;
    private final JdbcTemplate jdbcTemplate;
    private final DSLContext dsl;
    private final List<Long> ticketIds = new ArrayList<>();
    private final List<Long> escalationIds = new ArrayList<>();

    JdbcEscalationAckRepositoryPostgresTest(
            EscalationAckRepository repository, JdbcTemplate jdbcTemplate, DSLContext dsl) {
        this.repository = repository;
        this.jdbcTemplate = jdbcTemplate;
        this.dsl = dsl;
    }

    static boolean localDatabaseEnabled() {
        return Boolean.getBoolean("docker") || "true".equals(System.getenv("SUPPORTBOT_USE_LOCAL_DB"));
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
    void findsOnlyOpenManualUnacknowledgedEscalationsInTheThread() {
        long ackable = insertEscalation(CHANNEL, "100.000001", "100.000002", "manual", false, null);
        insertEscalation(CHANNEL, "100.000001", null, "bot", false, null);
        insertEscalation(CHANNEL, "100.000001", null, "manual", true, null);
        insertEscalation(CHANNEL, "100.000001", null, "manual", false, OPENED.plusHours(1));
        insertEscalation(OTHER_CHANNEL, "100.000001", null, "manual", false, null);
        insertEscalation(CHANNEL, "200.000001", null, "manual", false, null);
        long untracked = insertEscalation(CHANNEL, "100.000001", null, "manual", false, null);
        jdbcTemplate.update("UPDATE escalation SET ack_tracked = false WHERE id = ?", untracked);

        List<AckCandidate> result = repository.findAckableInThread(CHANNEL, MessageTs.of("100.000001"));

        assertThat(result).extracting(c -> c.id().id()).containsExactly(ackable);
        AckCandidate candidate = result.getFirst();
        assertThat(candidate.team()).isEqualTo(TEAM);
        assertThat(candidate.createdMessageTs()).isEqualTo(MessageTs.of("100.000002"));
        assertThat(candidate.openedAt()).isEqualTo(utc(OPENED).toInstant());
    }

    @Test
    void escalationsCreatedWhileCaptureIsOnAreTracked() {
        assertThat(ackTrackedOfEscalationCreatedWith(true)).isTrue();
    }

    @Test
    void escalationsCreatedWhileCaptureIsOffAreNotTracked() {
        assertThat(ackTrackedOfEscalationCreatedWith(false)).isFalse();
    }

    private @Nullable Boolean ackTrackedOfEscalationCreatedWith(boolean captureEnabled) {
        long ticketId = insertTicket(CHANNEL);
        var escalationRepository = new JdbcEscalationRepository(dsl, new EscalationAckProps(captureEnabled));

        Escalation created = escalationRepository.createIfNotExists(Escalation.createNew(
                new TicketId(ticketId),
                TEAM,
                ImmutableList.of(),
                new MessageRef(MessageTs.of("500.000001"), CHANNEL),
                EscalationSource.manual));

        assertThat(created).isNotNull();
        assertThat(created.id()).isNotNull();
        escalationIds.add(created.id().id());
        return jdbcTemplate.queryForObject(
                "SELECT ack_tracked FROM escalation WHERE id = ?",
                Boolean.class,
                created.id().id());
    }

    @Test
    void findsByThreadRootOrEscalationNotice() {
        long id = insertEscalation(CHANNEL, "300.000001", "300.000009", "manual", false, null);

        assertThat(repository.findAckableByMessage(CHANNEL, MessageTs.of("300.000001")))
                .extracting(c -> c.id().id())
                .containsExactly(id);
        assertThat(repository.findAckableByMessage(CHANNEL, MessageTs.of("300.000009")))
                .extracting(c -> c.id().id())
                .containsExactly(id);
        assertThat(repository.findAckableByMessage(CHANNEL, MessageTs.of("300.000005")))
                .isEmpty();
    }

    @Test
    void anAcknowledgementIsOnlyReplacedByAnEarlierOne() {
        long id = insertEscalation(CHANNEL, "500.000001", null, "manual", false, null);
        EscalationId escalationId = new EscalationId(id);
        Instant first = utc(OPENED.plusHours(2)).toInstant();

        assertThat(repository.markAcknowledged(escalationId, first)).isTrue();
        assertThat(repository.markAcknowledged(escalationId, first.plusSeconds(60)))
                .isFalse();
        assertThat(repository.markAcknowledged(escalationId, first.minusSeconds(60)))
                .isTrue();

        assertThat(jdbcTemplate.queryForObject(
                        "SELECT acknowledged_at FROM escalation WHERE id = ?", Timestamp.class, id))
                .isEqualTo(Timestamp.from(first.minusSeconds(60)));
    }

    private long insertTicket(String channel) {
        long ticketId = SummaryTestFixtures.insertTicket(
                jdbcTemplate,
                channel,
                "978912000." + UUID.randomUUID().toString().substring(0, 6),
                OPENED.minusHours(1),
                "opened",
                null);
        ticketIds.add(ticketId);
        return ticketId;
    }

    private long insertEscalation(
            String channel,
            String threadTs,
            @Nullable String createdMessageTs,
            String source,
            boolean resolved,
            @Nullable LocalDateTime acknowledgedAt) {
        long ticketId = insertTicket(channel);
        Long id = jdbcTemplate.queryForObject(
                """
                INSERT INTO escalation (
                    ticket_id, channel_id, thread_ts, created_message_ts, status, team, source, acknowledged_at)
                VALUES (?, ?, ?, ?, ?::escalation_status, ?, ?, ?) RETURNING id
                """,
                Long.class,
                ticketId,
                channel,
                threadTs,
                createdMessageTs,
                resolved ? "resolved" : "opened",
                TEAM,
                source,
                acknowledgedAt != null ? utc(acknowledgedAt) : null);
        if (id == null) {
            throw new IllegalStateException("escalation insert returned no id");
        }
        escalationIds.add(id);
        jdbcTemplate.update(
                "INSERT INTO escalation_log (escalation_id, event, date) VALUES (?, 'opened', ?)", id, utc(OPENED));
        if (resolved) {
            jdbcTemplate.update(
                    "INSERT INTO escalation_log (escalation_id, event, date) VALUES (?, 'resolved', ?)",
                    id,
                    utc(OPENED.plusHours(2)));
        }
        return id;
    }

    private static Timestamp utc(LocalDateTime time) {
        return Timestamp.from(time.toInstant(ZoneOffset.UTC));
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
        JdbcEscalationAckRepository jdbcEscalationAckRepository(DSLContext dslContext) {
            return new JdbcEscalationAckRepository(dslContext);
        }
    }
}
