package com.coreeng.supportbot.dashboard;

import com.coreeng.supportbot.dashboard.DashboardData.*;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Repository for dashboard analytics and SLA metrics.
 * All queries use aggregated_ticket_data and aggregated_escalation_data views.
 */
public interface DashboardRepository {

    // Response SLAs
    List<Double> getFirstResponseDurationDistribution(LocalDate dateFrom, LocalDate dateTo);

    ResponsePercentiles getFirstResponsePercentiles(LocalDate dateFrom, LocalDate dateTo);

    long getUnattendedQueriesCount(LocalDate dateFrom, LocalDate dateTo);

    // Resolution SLAs
    ResolutionPercentiles getResolutionPercentiles(LocalDate dateFrom, LocalDate dateTo);

    List<ResolutionDurationBucket> getResolutionDurationDistribution(LocalDate dateFrom, LocalDate dateTo);

    List<WeeklyResolutionTimes> getResolutionTimesByWeek(LocalDate dateFrom, LocalDate dateTo);

    UnresolvedTicketAges getUnresolvedTicketAges(LocalDate dateFrom, LocalDate dateTo);

    IncomingVsResolvedRate getIncomingVsResolvedRate(IncomingVsResolvedQuery query);

    // Escalation SLAs. A non-null escalationTeam limits each panel to escalations to that receiving team.
    EscalationRate getEscalationRate(LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam);

    default EscalationRate getEscalationRate(LocalDate dateFrom, LocalDate dateTo) {
        return getEscalationRate(dateFrom, dateTo, null);
    }

    List<ResolutionByEscalation> getResolutionEscalatedVsNot(
            LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam);

    default List<ResolutionByEscalation> getResolutionEscalatedVsNot(LocalDate dateFrom, LocalDate dateTo) {
        return getResolutionEscalatedVsNot(dateFrom, dateTo, null);
    }

    List<TeamScorecard> getEscalationTeamScorecard(
            LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam);

    default List<TeamScorecard> getEscalationTeamScorecard(LocalDate dateFrom, LocalDate dateTo) {
        return getEscalationTeamScorecard(dateFrom, dateTo, null);
    }

    List<EscalationTopic> getEscalationTopics(LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam);

    default List<EscalationTopic> getEscalationTopics(LocalDate dateFrom, LocalDate dateTo) {
        return getEscalationTopics(dateFrom, dateTo, null);
    }

    TimeBeforeEscalation getTimeBeforeEscalation(LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam);

    default TimeBeforeEscalation getTimeBeforeEscalation(LocalDate dateFrom, LocalDate dateTo) {
        return getTimeBeforeEscalation(dateFrom, dateTo, null);
    }

    EscalationAckPercentiles getEscalationAckPercentiles(
            LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam);

    default EscalationAckPercentiles getEscalationAckPercentiles(LocalDate dateFrom, LocalDate dateTo) {
        return getEscalationAckPercentiles(dateFrom, dateTo, null);
    }

    List<LifecycleStage> getEscalationLifecycle(LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam);

    default List<LifecycleStage> getEscalationLifecycle(LocalDate dateFrom, LocalDate dateTo) {
        return getEscalationLifecycle(dateFrom, dateTo, null);
    }

    List<TeamEscalationRate> getEscalationRateByTeam(
            LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam);

    default List<TeamEscalationRate> getEscalationRateByTeam(LocalDate dateFrom, LocalDate dateTo) {
        return getEscalationRateByTeam(dateFrom, dateTo, null);
    }

    // Weekly Trends
    List<WeeklyTicketCounts> getWeeklyTicketCounts();

    List<WeeklyComparison> getWeeklyComparison();

    List<TagCount> getTopEscalatedTagsThisWeek();

    List<TagResolutionTime> getResolutionTimeByTag(LocalDate dateFrom, LocalDate dateTo);
}
