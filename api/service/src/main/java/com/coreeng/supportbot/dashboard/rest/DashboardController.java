package com.coreeng.supportbot.dashboard.rest;

import com.coreeng.supportbot.config.EscalationAckProps;
import com.coreeng.supportbot.dashboard.DashboardData.*;
import com.coreeng.supportbot.dashboard.DashboardQueryService;
import com.coreeng.supportbot.dashboard.IncomingVsResolvedQuery;
import com.coreeng.supportbot.enums.EscalationTeamsRegistry;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * REST controller for dashboard analytics and SLA metrics.
 * All endpoints return JSON data for the frontend dashboard.
 */
@RestController
@RequestMapping("/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardQueryService dashboardQueryService;
    private final EscalationTeamsRegistry escalationTeamsRegistry;
    private final EscalationAckProps escalationAckProps;

    /** A blank team means all teams; anything else must be a configured escalation team code. */
    @Nullable private String checkedEscalationTeam(@Nullable String escalationTeam) {
        if (escalationTeam == null || escalationTeam.isBlank()) {
            return null;
        }
        if (escalationTeamsRegistry.findEscalationTeamByCode(escalationTeam) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown escalation team");
        }
        return escalationTeam;
    }

    // ===== Response SLA Endpoints =====

    @GetMapping("/first-response-distribution")
    public List<Double> getFirstResponseDurationDistribution(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo) {
        return dashboardQueryService.getFirstResponseDurationDistribution(dateFrom, dateTo);
    }

    @GetMapping("/first-response-percentiles")
    public ResponsePercentiles getFirstResponsePercentiles(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo) {
        return dashboardQueryService.getFirstResponsePercentiles(dateFrom, dateTo);
    }

    @GetMapping("/unattended-queries-count")
    public UnattendedCount getUnattendedQueriesCount(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo) {
        return new UnattendedCount(dashboardQueryService.getUnattendedQueriesCount(dateFrom, dateTo));
    }

    // ===== Resolution SLA Endpoints =====

    @GetMapping("/resolution-percentiles")
    public ResolutionPercentiles getResolutionPercentiles(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo) {
        return dashboardQueryService.getResolutionPercentiles(dateFrom, dateTo);
    }

    @GetMapping("/resolution-duration-distribution")
    public List<ResolutionDurationBucket> getResolutionDurationDistribution(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo) {
        return dashboardQueryService.getResolutionDurationDistribution(dateFrom, dateTo);
    }

    @GetMapping("/resolution-times-by-week")
    public List<WeeklyResolutionTimes> getResolutionTimesByWeek(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo) {
        return dashboardQueryService.getResolutionTimesByWeek(dateFrom, dateTo);
    }

    @GetMapping("/unresolved-ticket-ages")
    public UnresolvedTicketAges getUnresolvedTicketAges(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo) {
        return dashboardQueryService.getUnresolvedTicketAges(dateFrom, dateTo);
    }

    @GetMapping("/incoming-vs-resolved-rate")
    public IncomingVsResolvedRate getIncomingVsResolvedRate(
            @RequestParam(required = false) @Nullable List<String> teams,
            @RequestParam(required = false) @Nullable Boolean allTime,
            @RequestParam(required = false) IncomingVsResolvedQuery.@Nullable Granularity granularity,
            @RequestParam(required = false) @Nullable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @Nullable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo) {
        IncomingVsResolvedQuery query =
                new IncomingVsResolvedQuery(dateFrom, dateTo, Boolean.TRUE.equals(allTime), teams, granularity);
        return dashboardQueryService.getIncomingVsResolvedRate(query);
    }

    // ===== Escalation SLA Endpoints =====

    @GetMapping("/escalation-rate")
    public EscalationRate getEscalationRate(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) @Nullable String escalationTeam) {
        return dashboardQueryService.getEscalationRate(dateFrom, dateTo, checkedEscalationTeam(escalationTeam));
    }

    @GetMapping("/resolution-escalated-vs-not")
    public List<ResolutionByEscalation> getResolutionEscalatedVsNot(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) @Nullable String escalationTeam) {
        return dashboardQueryService.getResolutionEscalatedVsNot(
                dateFrom, dateTo, checkedEscalationTeam(escalationTeam));
    }

    @GetMapping("/escalation-team-scorecard")
    public List<TeamScorecard> getEscalationTeamScorecard(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) @Nullable String escalationTeam) {
        return dashboardQueryService.getEscalationTeamScorecard(
                dateFrom, dateTo, checkedEscalationTeam(escalationTeam));
    }

    @GetMapping("/escalation-topics")
    public List<EscalationTopic> getEscalationTopics(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) @Nullable String escalationTeam) {
        return dashboardQueryService.getEscalationTopics(dateFrom, dateTo, checkedEscalationTeam(escalationTeam));
    }

    @GetMapping("/time-before-escalation")
    public TimeBeforeEscalation getTimeBeforeEscalation(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) @Nullable String escalationTeam) {
        return dashboardQueryService.getTimeBeforeEscalation(dateFrom, dateTo, checkedEscalationTeam(escalationTeam));
    }

    /** Whether escalation acknowledgements are captured, so the dashboard knows to show them. */
    @GetMapping("/escalation-ack-enabled")
    public FeatureStatus getEscalationAckEnabled() {
        return new FeatureStatus(escalationAckProps.enabled());
    }

    @GetMapping("/escalation-ack-percentiles")
    public EscalationAckPercentiles getEscalationAckPercentiles(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) @Nullable String escalationTeam) {
        if (!escalationAckProps.enabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return dashboardQueryService.getEscalationAckPercentiles(
                dateFrom, dateTo, checkedEscalationTeam(escalationTeam));
    }

    @GetMapping("/escalation-rate-by-team")
    public List<TeamEscalationRate> getEscalationRateByTeam(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) @Nullable String escalationTeam) {
        return dashboardQueryService.getEscalationRateByTeam(dateFrom, dateTo, checkedEscalationTeam(escalationTeam));
    }

    // ===== Weekly Trends Endpoints =====

    @GetMapping("/weekly-ticket-counts")
    public List<WeeklyTicketCounts> getWeeklyTicketCounts() {
        return dashboardQueryService.getWeeklyTicketCounts();
    }

    @GetMapping("/weekly-comparison")
    public List<WeeklyComparison> getWeeklyComparison() {
        return dashboardQueryService.getWeeklyComparison();
    }

    @GetMapping("/top-escalated-tags-this-week")
    public List<TagCount> getTopEscalatedTagsThisWeek() {
        return dashboardQueryService.getTopEscalatedTagsThisWeek();
    }

    @GetMapping("/resolution-time-by-tag")
    public List<TagResolutionTime> getResolutionTimeByTag(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo) {
        return dashboardQueryService.getResolutionTimeByTag(dateFrom, dateTo);
    }

    // Response wrapper for count
    public record UnattendedCount(long count) {}

    public record FeatureStatus(boolean enabled) {}
}
