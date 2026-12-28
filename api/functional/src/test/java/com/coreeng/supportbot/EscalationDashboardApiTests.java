package com.coreeng.supportbot;

import static com.coreeng.supportbot.testkit.UserRole.support;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.coreeng.supportbot.testkit.Config;
import com.coreeng.supportbot.testkit.MessageTs;
import com.coreeng.supportbot.testkit.SlackWiremock;
import com.coreeng.supportbot.testkit.Stub;
import com.coreeng.supportbot.testkit.SupportBotClient;
import com.coreeng.supportbot.testkit.TestKit;
import com.coreeng.supportbot.testkit.TestKitExtension;
import com.coreeng.supportbot.testkit.Ticket;
import com.coreeng.supportbot.testkit.UserProfileToGet;
import com.google.common.collect.ImmutableList;
import io.restassured.filter.log.LogDetail;
import io.restassured.response.Response;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/** Escalation dashboard endpoints, through the real security chain and database. */
@ExtendWith(TestKitExtension.class)
public class EscalationDashboardApiTests {

    private static final String TEST_BYPASS_USER = "test@functional.test";
    private static final String SUPPORT_ENGINEER_ROLE = "support";
    private static final String LEADERSHIP_ROLE = "leadership";

    // Not "leadership": TestAuthBypassFilter grants it SUPPORT_ENGINEER too. "escalation" has neither.
    private static final String NON_DASHBOARD_ROLE = "escalation";

    // A fixed past window that no test seeds tickets into, so the responses are empty (or all zero) and deterministic.
    private static final String EMPTY_WINDOW = "?dateFrom=1999-01-04&dateTo=1999-01-08";

    private static final List<String> ESCALATION_ENDPOINTS = List.of(
            "/dashboard/escalation-rate",
            "/dashboard/resolution-escalated-vs-not",
            "/dashboard/escalation-team-scorecard",
            "/dashboard/escalation-topics",
            "/dashboard/time-before-escalation",
            "/dashboard/escalation-rate-by-team",
            "/dashboard/escalation-ack-percentiles");

    // A new Slack user each run: the service caches user profiles, so a reused one could already be cached, by
    // another test or by an earlier run against the same service.
    private static final String ACK_RESPONDER_ID =
            "U" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase(Locale.ROOT);

    private Config config;
    private SupportBotClient supportBotClient;
    private TestKit testKit;
    private SlackWiremock slackWiremock;

    @Test
    void escalationEndpoints_areLimitedToLeadershipAndSupportEngineers() {
        for (String endpoint : ESCALATION_ENDPOINTS) {
            String path = endpoint + EMPTY_WINDOW;
            assertThat(supportBotClient.getStatusCodeAsRole(path, NON_DASHBOARD_ROLE))
                    .as(endpoint)
                    .isEqualTo(403);
            assertThat(supportBotClient.getStatusCodeAsRole(path, SUPPORT_ENGINEER_ROLE))
                    .as(endpoint)
                    .isEqualTo(200);
            assertThat(supportBotClient.getStatusCodeAsRole(path, LEADERSHIP_ROLE))
                    .as(endpoint)
                    .isEqualTo(200);
        }
    }

    // Not in ESCALATION_ENDPOINTS: it takes no team, so it has no unknown-team check.
    @Test
    void escalationAckEnabled_isLimitedToLeadershipAndSupportEngineers() {
        String path = "/dashboard/escalation-ack-enabled";

        assertThat(supportBotClient.getStatusCodeAsRole(path, NON_DASHBOARD_ROLE))
                .isEqualTo(403);
        for (String role : List.of(SUPPORT_ENGINEER_ROLE, LEADERSHIP_ROLE)) {
            var response = get(role, path);
            assertThat(response.statusCode()).as(role).isEqualTo(200);
            assertThat(response.jsonPath().getBoolean("enabled")).as(role).isTrue();
        }
    }

    @Test
    void escalationEndpoints_returnEmptyShapesForAnEmptyWindow() {
        var rate = get(SUPPORT_ENGINEER_ROLE, "/dashboard/escalation-rate" + EMPTY_WINDOW);
        assertThat(rate.statusCode()).isEqualTo(200);
        assertThat(rate.jsonPath().getString("granularity")).isEqualTo("DAY");
        // Every day of the window is present, with no tickets.
        assertThat(rate.jsonPath().getList("data.date"))
                .containsExactly("1999-01-04", "1999-01-05", "1999-01-06", "1999-01-07", "1999-01-08");
        assertThat(rate.jsonPath().getList("data.tickets", Long.class)).containsOnly(0L);

        var wait = get(SUPPORT_ENGINEER_ROLE, "/dashboard/time-before-escalation" + EMPTY_WINDOW);
        assertThat(wait.statusCode()).isEqualTo(200);
        assertThat(wait.jsonPath().getLong("escalations")).isZero();

        var ack = get(SUPPORT_ENGINEER_ROLE, "/dashboard/escalation-ack-percentiles" + EMPTY_WINDOW);
        assertThat(ack.statusCode()).isEqualTo(200);
        assertThat(ack.jsonPath().getLong("acknowledged")).isZero();
        assertThat(ack.jsonPath().getLong("total")).isZero();
        assertThat(ack.jsonPath().getLong("resolvedWithoutAck")).isZero();
        assertThat(ack.jsonPath().getLong("resolvedAfterAck")).isZero();

        for (String endpoint : List.of(
                "/dashboard/resolution-escalated-vs-not",
                "/dashboard/escalation-team-scorecard",
                "/dashboard/escalation-topics",
                "/dashboard/escalation-rate-by-team")) {
            var response = get(SUPPORT_ENGINEER_ROLE, endpoint + EMPTY_WINDOW);
            assertThat(response.statusCode()).as(endpoint).isEqualTo(200);
            assertThat(response.jsonPath().getList("$")).as(endpoint).isEmpty();
        }
    }

    @Test
    void escalationEndpoints_rejectAnUnknownEscalationTeam() {
        for (String endpoint : ESCALATION_ENDPOINTS) {
            var response = get(SUPPORT_ENGINEER_ROLE, endpoint + EMPTY_WINDOW + "&escalationTeam=not-a-team");
            assertThat(response.statusCode()).as(endpoint).isEqualTo(400);
        }
    }

    @Test
    void aThreadReplyFromTheEscalatedTeamIsRecordedAsAnAcknowledgement() {
        // given: a manual escalation to a team, and a Slack user who belongs to the platform team with the same code
        // but not to its Slack group, which is empty by default
        Config.EscalationTeam team = config.escalationTeams().getLast();
        String memberEmail = config.tenants().stream()
                .filter(tenant -> tenant.name().equals(team.code()))
                .findFirst()
                .orElseThrow()
                .users()
                .getFirst()
                .email();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        String window =
                "?dateFrom=" + today.minusDays(1) + "&dateTo=" + today.plusDays(1) + "&escalationTeam=" + team.code();
        long acknowledgedBefore = acknowledged(window);

        TestKit.RoledTestKit asSupport = testKit.as(support);
        MessageTs queryTs = MessageTs.now();
        Ticket ticket = asSupport.ticket().create(t -> t.queryTs(queryTs).createdMessageTs(MessageTs.now()));
        ticket.escalateViaTestApi(MessageTs.now(), team.code(), ImmutableList.of("networking"));

        Stub responderProfile = slackWiremock.stubGetUserProfileById(UserProfileToGet.builder()
                .description("ack responder profile")
                .userId(ACK_RESPONDER_ID)
                .email(memberEmail)
                .build());
        try {
            // when: the team member replies in the ticket thread. The reply is stamped a few seconds ahead, because
            // MessageTs.now() keeps only the current second and an acknowledgement must come after the escalation.
            MessageTs replyTs = new MessageTs(Instant.now().plusSeconds(5));
            asSupport.slack().postThreadReplyAs(ACK_RESPONDER_ID, replyTs, queryTs, "Looking at this now");

            // then: the escalation counts as acknowledged on the dashboard
            await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(acknowledged(window)).isEqualTo(acknowledgedBefore + 1));
            responderProfile.assertIsCalled();
        } finally {
            responderProfile.cleanUp();
        }
    }

    @Test
    void aThreadReplyFromTheEscalationTeamsSlackGroupIsRecordedAsAnAcknowledgement() {
        // given: a manual escalation to a team, and a Slack user who is only in the Slack group the escalation mentions
        Config.EscalationTeam team = config.escalationTeams().stream()
                .filter(t -> t.slackGroupId().equals(SlackWiremock.ESCALATION_GROUP_ID))
                .findFirst()
                .orElseThrow();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        String window =
                "?dateFrom=" + today.minusDays(1) + "&dateTo=" + today.plusDays(1) + "&escalationTeam=" + team.code();
        long acknowledgedBefore = acknowledged(window);

        TestKit.RoledTestKit asSupport = testKit.as(support);
        MessageTs queryTs = MessageTs.now();
        Ticket ticket = asSupport.ticket().create(t -> t.queryTs(queryTs).createdMessageTs(MessageTs.now()));
        ticket.escalateViaTestApi(MessageTs.now(), team.code(), ImmutableList.of("networking"));

        // when: the group member replies in the ticket thread, a few seconds ahead as in the test above
        MessageTs replyTs = new MessageTs(Instant.now().plusSeconds(5));
        asSupport.slack().postThreadReplyAs(SlackWiremock.ESCALATION_GROUP_MEMBER_ID, replyTs, queryTs, "On it");

        // then: the escalation counts as acknowledged on the dashboard
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(acknowledged(window)).isEqualTo(acknowledgedBefore + 1));
    }

    private long acknowledged(String window) {
        var response = get(SUPPORT_ENGINEER_ROLE, "/dashboard/escalation-ack-percentiles" + window);
        assertThat(response.statusCode()).isEqualTo(200);
        return response.jsonPath().getLong("acknowledged");
    }

    private Response get(String role, String path) {
        return given().header("X-Test-User", TEST_BYPASS_USER)
                .header("X-Test-Role", role)
                .when()
                .get(config.supportBot().baseUrl() + path)
                .then()
                .log()
                .ifValidationFails(LogDetail.ALL, true)
                .extract()
                .response();
    }
}
