package com.coreeng.supportbot.dashboard.rest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.coreeng.supportbot.config.EscalationAckProps;
import com.coreeng.supportbot.dashboard.DashboardData.EscalationAckPercentiles;
import com.coreeng.supportbot.dashboard.DashboardData.EscalationRate;
import com.coreeng.supportbot.dashboard.DashboardData.EscalationRatePoint;
import com.coreeng.supportbot.dashboard.DashboardData.EscalationTopic;
import com.coreeng.supportbot.dashboard.DashboardData.Granularity;
import com.coreeng.supportbot.dashboard.DashboardData.IncomingVsResolved;
import com.coreeng.supportbot.dashboard.DashboardData.IncomingVsResolvedRate;
import com.coreeng.supportbot.dashboard.DashboardData.ResolutionByEscalation;
import com.coreeng.supportbot.dashboard.DashboardData.TeamEscalationRate;
import com.coreeng.supportbot.dashboard.DashboardData.TeamScorecard;
import com.coreeng.supportbot.dashboard.DashboardData.TimeBeforeEscalation;
import com.coreeng.supportbot.dashboard.DashboardQueryService;
import com.coreeng.supportbot.dashboard.IncomingVsResolvedQuery;
import com.coreeng.supportbot.enums.EscalationTeam;
import com.coreeng.supportbot.enums.EscalationTeamsRegistry;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@ExtendWith(MockitoExtension.class)
class DashboardControllerTest {

    @Mock
    private DashboardQueryService dashboardQueryService;

    @Mock
    private EscalationTeamsRegistry escalationTeamsRegistry;

    private DashboardController controller;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvcWithAckCapture(true);
    }

    private void mockMvcWithAckCapture(boolean enabled) {
        controller = new DashboardController(
                dashboardQueryService, escalationTeamsRegistry, new EscalationAckProps(enabled));
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void escalationAckEnabled_reportsTheSetting() throws Exception {
        mockMvc.perform(get("/dashboard/escalation-ack-enabled"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));

        mockMvcWithAckCapture(false);

        mockMvc.perform(get("/dashboard/escalation-ack-enabled"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
    }

    @Test
    void escalationAckPercentiles_isNotFoundWhileCaptureIsOff() throws Exception {
        mockMvcWithAckCapture(false);

        mockMvc.perform(withRange(get("/dashboard/escalation-ack-percentiles"))).andExpect(status().isNotFound());
        verifyNoInteractions(dashboardQueryService);
    }

    @Test
    void getIncomingVsResolvedRate_forwardsExtendedParams() {
        LocalDate from = LocalDate.of(2026, 1, 1);
        LocalDate to = LocalDate.of(2026, 1, 31);
        List<String> teams = List.of("team-a", "team-b");
        IncomingVsResolvedQuery query =
                new IncomingVsResolvedQuery(from, to, true, teams, IncomingVsResolvedQuery.Granularity.AUTO);
        when(dashboardQueryService.getIncomingVsResolvedRate(query))
                .thenReturn(new IncomingVsResolvedRate(Granularity.DAY, List.of()));

        controller.getIncomingVsResolvedRate(teams, true, IncomingVsResolvedQuery.Granularity.AUTO, from, to);

        verify(dashboardQueryService).getIncomingVsResolvedRate(query);
    }

    @Test
    void getIncomingVsResolvedRate_reliesOnQueryObjectForNullTeamNormalization() {
        IncomingVsResolvedQuery query =
                new IncomingVsResolvedQuery(null, null, false, null, IncomingVsResolvedQuery.Granularity.AUTO);
        when(dashboardQueryService.getIncomingVsResolvedRate(query))
                .thenReturn(new IncomingVsResolvedRate(Granularity.DAY, List.of()));

        controller.getIncomingVsResolvedRate(null, null, IncomingVsResolvedQuery.Granularity.AUTO, null, null);

        verify(dashboardQueryService).getIncomingVsResolvedRate(query);
    }

    @Test
    void incomingVsResolvedRate_acceptsUppercaseGranularityBinding() throws Exception {
        when(dashboardQueryService.getIncomingVsResolvedRate(any()))
                .thenReturn(new IncomingVsResolvedRate(
                        Granularity.HOUR, List.of(new IncomingVsResolved("2026-01-01T00:00:00Z", 2, 1))));

        mockMvc.perform(get("/dashboard/incoming-vs-resolved-rate")
                        .param("granularity", "AUTO")
                        .param("allTime", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.granularity").value("HOUR"))
                .andExpect(jsonPath("$.data[0].incoming").value(2));

        verify(dashboardQueryService).getIncomingVsResolvedRate(any());
    }

    @Test
    void escalationRate_forwardsDatesAndSerialisesPoints() throws Exception {
        LocalDate from = LocalDate.of(2026, 1, 1);
        LocalDate to = LocalDate.of(2026, 1, 7);
        when(dashboardQueryService.getEscalationRate(from, to, null))
                .thenReturn(new EscalationRate(
                        Granularity.DAY, List.of(new EscalationRatePoint("2026-01-01", 4, 1, 0.25))));

        mockMvc.perform(get("/dashboard/escalation-rate")
                        .param("dateFrom", "2026-01-01")
                        .param("dateTo", "2026-01-07"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.granularity").value("DAY"))
                .andExpect(jsonPath("$.data[0].tickets").value(4))
                .andExpect(jsonPath("$.data[0].escalatedTickets").value(1))
                .andExpect(jsonPath("$.data[0].rate").value(0.25));
    }

    @Test
    void resolutionEscalatedVsNot_serialisesGroups() throws Exception {
        when(dashboardQueryService.getResolutionEscalatedVsNot(FROM, TO, null))
                .thenReturn(List.of(new ResolutionByEscalation(true, 2, 100.0, 200.0)));

        mockMvc.perform(withRange(get("/dashboard/resolution-escalated-vs-not")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].escalated").value(true))
                .andExpect(jsonPath("$[0].p90").value(200.0));
    }

    @Test
    void escalationTeamScorecard_serialisesMissingPercentilesAsNull() throws Exception {
        when(dashboardQueryService.getEscalationTeamScorecard(FROM, TO, null))
                .thenReturn(List.of(new TeamScorecard("team-a", 3, 3, null, null, null, null, null)));

        mockMvc.perform(withRange(get("/dashboard/escalation-team-scorecard")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].team").value("team-a"))
                .andExpect(jsonPath("$[0].open").value(3))
                .andExpect(jsonPath("$[0].resolutionP50").doesNotExist());
    }

    @Test
    void escalationTeamScorecard_serialisesAckColumns() throws Exception {
        when(dashboardQueryService.getEscalationTeamScorecard(FROM, TO, null))
                .thenReturn(List.of(new TeamScorecard("team-a", 4, 1, 3600.0, 7200.0, 600.0, 1800.0, 0.75)));

        mockMvc.perform(withRange(get("/dashboard/escalation-team-scorecard")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].ackP50").value(600.0))
                .andExpect(jsonPath("$[0].ackP90").value(1800.0))
                .andExpect(jsonPath("$[0].acknowledgedPct").value(0.75));
    }

    @Test
    void escalationAckPercentiles_serialisesCountsAndPercentiles() throws Exception {
        when(dashboardQueryService.getEscalationAckPercentiles(FROM, TO, null))
                .thenReturn(new EscalationAckPercentiles(3, 4, 1, 900.0, 4680.0, 2, 10800.0, 14400.0));

        mockMvc.perform(withRange(get("/dashboard/escalation-ack-percentiles")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.acknowledged").value(3))
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.resolvedWithoutAck").value(1))
                .andExpect(jsonPath("$.p50").value(900.0))
                .andExpect(jsonPath("$.p90").value(4680.0))
                .andExpect(jsonPath("$.resolvedAfterAck").value(2))
                .andExpect(jsonPath("$.ackToResolvedP50").value(10800.0))
                .andExpect(jsonPath("$.ackToResolvedP90").value(14400.0));
    }

    @Test
    void escalationTopics_serialisesRanking() throws Exception {
        when(dashboardQueryService.getEscalationTopics(FROM, TO, null))
                .thenReturn(List.of(new EscalationTopic("tag-a", 2, 50.0, 100.0, null)));

        mockMvc.perform(withRange(get("/dashboard/escalation-topics")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].tag").value("tag-a"))
                .andExpect(jsonPath("$[0].totalSeconds").value(100.0))
                .andExpect(jsonPath("$[0].avgWaitSeconds").doesNotExist());
    }

    @Test
    void timeBeforeEscalation_serialisesPercentiles() throws Exception {
        when(dashboardQueryService.getTimeBeforeEscalation(FROM, TO, null))
                .thenReturn(new TimeBeforeEscalation(3, 3600.0, 6480.0));

        mockMvc.perform(withRange(get("/dashboard/time-before-escalation")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.escalations").value(3))
                .andExpect(jsonPath("$.p90").value(6480.0));
    }

    @Test
    void escalationRateByTeam_serialisesRows() throws Exception {
        when(dashboardQueryService.getEscalationRateByTeam(FROM, TO, null))
                .thenReturn(List.of(new TeamEscalationRate("team-a", 4, 1, 0.25)));

        mockMvc.perform(withRange(get("/dashboard/escalation-rate-by-team")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].team").value("team-a"))
                .andExpect(jsonPath("$[0].escalatedTickets").value(1))
                .andExpect(jsonPath("$[0].rate").value(0.25));
    }

    private static final LocalDate FROM = LocalDate.of(2026, 1, 1);
    private static final LocalDate TO = LocalDate.of(2026, 1, 7);

    @Test
    void escalationEndpoints_passAConfiguredTeamThrough() throws Exception {
        when(escalationTeamsRegistry.findEscalationTeamByCode("team-a"))
                .thenReturn(new EscalationTeam("Team A", "team-a", "slack:S0123456789"));
        when(dashboardQueryService.getEscalationAckPercentiles(FROM, TO, "team-a"))
                .thenReturn(new EscalationAckPercentiles(1, 2, 1, 60.0, 60.0, 0, 0.0, 0.0));

        mockMvc.perform(withRange(get("/dashboard/escalation-ack-percentiles")).param("escalationTeam", "team-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));
    }

    @Test
    void escalationEndpoints_rejectAnUnknownTeam() throws Exception {
        when(escalationTeamsRegistry.findEscalationTeamByCode("nope")).thenReturn(null);

        mockMvc.perform(withRange(get("/dashboard/escalation-ack-percentiles")).param("escalationTeam", "nope"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(dashboardQueryService);
    }

    @Test
    void escalationEndpoints_treatABlankTeamAsAllTeams() throws Exception {
        when(dashboardQueryService.getEscalationAckPercentiles(FROM, TO, null))
                .thenReturn(new EscalationAckPercentiles(0, 0, 0, 0.0, 0.0, 0, 0.0, 0.0));

        mockMvc.perform(withRange(get("/dashboard/escalation-ack-percentiles")).param("escalationTeam", ""))
                .andExpect(status().isOk());
        verifyNoInteractions(escalationTeamsRegistry);
    }

    private static MockHttpServletRequestBuilder withRange(MockHttpServletRequestBuilder request) {
        return request.param("dateFrom", FROM.toString()).param("dateTo", TO.toString());
    }

    @Test
    void incomingVsResolvedRate_rejectsLowercaseGranularityBinding() throws Exception {
        mockMvc.perform(get("/dashboard/incoming-vs-resolved-rate").param("granularity", "auto"))
                .andExpect(status().isBadRequest());
    }
}
