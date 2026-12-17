package com.coreeng.supportbot.security;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.coreeng.supportbot.issuelink.IssueLink;
import com.coreeng.supportbot.issuelink.IssueLinkController;
import com.coreeng.supportbot.issuelink.IssueLinkService;
import com.coreeng.supportbot.issuelink.LinkedIssue;
import com.coreeng.supportbot.teams.SupportTeamService;
import com.coreeng.supportbot.teams.Team;
import com.coreeng.supportbot.teams.TeamService;
import com.coreeng.supportbot.teams.TeamType;
import com.coreeng.supportbot.ticket.TicketId;
import com.coreeng.supportbot.ticket.TicketStatus;
import com.google.common.collect.ImmutableList;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * The issues from tickets are open to every signed-in user, like Tickets and Escalations (ADR-003), and to no one else.
 */
@WebMvcTest(
        controllers = IssueLinkController.class,
        properties = {
            "security.jwt.secret=test-jwt-secret-for-unit-tests-minimum-256-bits",
            "security.test-bypass.enabled=false"
        })
@Import(SecurityConfig.class)
class IssueLinkAuthorizationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private IssueLinkService issueLinkService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private AuthCodeStore authCodeStore;

    @MockitoBean
    private TeamService teamService;

    @MockitoBean
    private SupportTeamService supportTeamService;

    @MockitoBean
    private OAuth2AvailabilityChecker oauth2AvailabilityChecker;

    @MockitoBean
    private AllowListService allowListService;

    @MockitoBean
    private JwtGroupTeamMerger jwtGroupTeamMerger;

    // See AnalysisPromptAuthorizationTest for why this is a real bean rather than a @MockitoBean
    @TestConfiguration(proxyBeanMethods = false)
    static class CorsTestConfig {
        @Bean
        CorsConfigurationSource corsConfigurationSource() {
            return new UrlBasedCorsConfigurationSource();
        }

        @Bean
        Clock clock() {
            return Clock.fixed(Instant.parse("2026-01-10T12:00:00Z"), ZoneOffset.UTC);
        }
    }

    private static JwtAuthenticationToken tenantUser() {
        var principal = new UserPrincipal(
                "user@example.com",
                "Test User",
                ImmutableList.of(new Team("Test Tenant", "test-tenant", ImmutableList.of(TeamType.TENANT))),
                ImmutableList.of(Role.USER));
        return new JwtAuthenticationToken(principal, "test-token");
    }

    @Test
    void issues_areReturnedToTenants_inTheShapeTheUiReads() throws Exception {
        Instant linked = Instant.parse("2026-01-03T09:00:00Z");
        when(issueLinkService.listIssues(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 7)))
                .thenReturn(ImmutableList.of(new LinkedIssue(
                        IssueLink.of("https://github.com/org/repo/issues/1"),
                        linked,
                        ImmutableList.of(new LinkedIssue.LinkedTicket(
                                new TicketId(7),
                                TicketStatus.closed,
                                "team-a",
                                linked,
                                ImmutableList.of("escalation-a"))))));

        mockMvc.perform(get("/issue-links")
                        .param("dateFrom", "2026-01-01")
                        .param("dateTo", "2026-01-07")
                        .with(authentication(tenantUser())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].url").value("https://github.com/org/repo/issues/1"))
                .andExpect(jsonPath("$[0].label").value("org/repo#1"))
                .andExpect(jsonPath("$[0].lastLinkedAt").exists())
                .andExpect(jsonPath("$[0].tickets[0].id").value(7))
                .andExpect(jsonPath("$[0].tickets[0].status").value("closed"))
                .andExpect(jsonPath("$[0].tickets[0].team").value("team-a"))
                .andExpect(jsonPath("$[0].tickets[0].linkedAt").exists())
                .andExpect(jsonPath("$[0].tickets[0].escalatedTo[0]").value("escalation-a"));
    }

    @Test
    void issues_withoutDates_coverTheLastWeek() throws Exception {
        when(issueLinkService.listIssues(LocalDate.of(2026, 1, 4), LocalDate.of(2026, 1, 10)))
                .thenReturn(ImmutableList.of());

        mockMvc.perform(get("/issue-links").with(authentication(tenantUser())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void issues_overMoreThanAYear_areABadRequest() throws Exception {
        mockMvc.perform(get("/issue-links")
                        .param("dateFrom", "2024-01-01")
                        .param("dateTo", "2026-01-07")
                        .with(authentication(tenantUser())))
                .andExpect(status().isBadRequest());
    }

    @Test
    void issues_rejectUnauthenticatedRequests() throws Exception {
        mockMvc.perform(get("/issue-links")).andExpect(status().isUnauthorized());
    }
}
