package com.coreeng.supportbot.dashboard;

import static com.coreeng.supportbot.util.JooqUtils.nullToZero;

import com.coreeng.supportbot.dashboard.DashboardData.*;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * JDBC implementation of DashboardRepository using JOOQ for raw SQL queries.
 * All queries use the aggregated_ticket_data and aggregated_escalation_data views.
 */
@Repository
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class JdbcDashboardRepository implements DashboardRepository {

    private final DSLContext dsl;
    private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final long DEFAULT_INCOMING_VS_RESOLVED_LOOKBACK_DAYS = 7;

    // ===== Response SLAs =====

    @Override
    public List<Double> getFirstResponseDurationDistribution(LocalDate dateFrom, LocalDate dateTo) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "query_posted_ts");

        String sql = """
            SELECT
                EXTRACT(EPOCH FROM business_time_between(
                    query_posted_ts,
                    first_open_ts,
                    'Europe/London'
                )) AS duration
            FROM aggregated_ticket_data
            WHERE first_open_ts IS NOT NULL
              AND query_posted_ts IS NOT NULL
              AND first_open_ts > query_posted_ts
              %s
            ORDER BY ticket_id
            """.formatted(dateFilter);

        return dsl
                .resultQuery(sql)
                .fetch(r -> {
                    Double d = r.get("duration", Double.class);
                    return d != null && d > 0 ? d : null;
                })
                .stream()
                .filter(d -> d != null)
                .toList();
    }

    @Override
    public ResponsePercentiles getFirstResponsePercentiles(LocalDate dateFrom, LocalDate dateTo) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "first_open_ts");

        String sql = """
            WITH response_durations AS (
                SELECT
                    EXTRACT(EPOCH FROM business_time_between(
                        query_posted_ts::timestamptz,
                        first_open_ts::timestamptz,
                        'Europe/London'
                    )) AS duration
                FROM aggregated_ticket_data
                WHERE first_open_ts IS NOT NULL
                  AND query_posted_ts IS NOT NULL
                  AND first_open_ts::timestamptz > query_posted_ts::timestamptz
                  %s
            )
            SELECT
                percentile_cont(0.5) WITHIN GROUP (ORDER BY duration) AS p50,
                percentile_cont(0.9) WITHIN GROUP (ORDER BY duration) AS p90
            FROM response_durations
            WHERE duration IS NOT NULL AND duration > 0
            """.formatted(dateFilter);

        var result = dsl.resultQuery(sql).fetchOne();

        if (result == null) {
            return new ResponsePercentiles(0.0, 0.0);
        }
        return new ResponsePercentiles(
                nullToZero(result.get("p50", Double.class)), nullToZero(result.get("p90", Double.class)));
    }

    @Override
    public long getUnattendedQueriesCount(LocalDate dateFrom, LocalDate dateTo) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "query_posted_ts");

        String sql = """
            SELECT COUNT(*) AS count
            FROM aggregated_ticket_data
            WHERE ticket_id IS NULL
              %s
            """.formatted(dateFilter);

        var result = dsl.resultQuery(sql).fetchOne();

        return result != null ? nullToZero(result.get("count", Long.class)) : 0;
    }

    // ===== Resolution SLAs =====

    @Override
    public ResolutionPercentiles getResolutionPercentiles(LocalDate dateFrom, LocalDate dateTo) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "first_open_ts");

        String sql = """
            SELECT
                percentile_cont(0.5) WITHIN GROUP (ORDER BY duration) AS p50,
                percentile_cont(0.75) WITHIN GROUP (ORDER BY duration) AS p75,
                percentile_cont(0.9) WITHIN GROUP (ORDER BY duration) AS p90
            FROM (
                SELECT
                    ticket_id,
                    EXTRACT(EPOCH FROM business_time_between(
                        first_open_ts::timestamptz,
                        last_closed_ts::timestamptz,
                        'Europe/London'
                    )) AS duration
                FROM aggregated_ticket_data
                WHERE last_closed_ts IS NOT NULL
                  AND first_open_ts IS NOT NULL
                  AND last_closed_ts::timestamptz > first_open_ts::timestamptz
                  %s
            ) sub
            WHERE duration IS NOT NULL AND duration > 0
            """.formatted(dateFilter);

        var result = dsl.resultQuery(sql).fetchOne();

        if (result == null) {
            return new ResolutionPercentiles(0.0, 0.0, 0.0);
        }
        return new ResolutionPercentiles(
                nullToZero(result.get("p50", Double.class)),
                nullToZero(result.get("p75", Double.class)),
                nullToZero(result.get("p90", Double.class)));
    }

    @Override
    public List<ResolutionDurationBucket> getResolutionDurationDistribution(LocalDate dateFrom, LocalDate dateTo) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "first_open_ts");

        String sql = """
            WITH durations AS (
                SELECT
                    EXTRACT(EPOCH FROM business_time_between(
                        first_open_ts,
                        last_closed_ts,
                        'Europe/London'
                    )) AS duration_seconds
                FROM aggregated_ticket_data
                WHERE last_closed_ts IS NOT NULL
                  AND first_open_ts IS NOT NULL
                  AND last_closed_ts > first_open_ts
                  %s
            )
            SELECT
                bucket,
                COUNT(*) AS count
            FROM (
                SELECT width_bucket(duration_seconds, ARRAY[
                    900,       -- 15m
                    1800,      -- 30m
                    3600,      -- 1h
                    7200,      -- 2h
                    14400,     -- 4h
                    28800,     -- 8h
                    86400,     -- 24h
                    259200,    -- 3d
                    604800     -- 7d
                ])::int AS bucket
                FROM durations
                WHERE duration_seconds IS NOT NULL AND duration_seconds > 0
            ) b
            WHERE bucket IS NOT NULL AND bucket >= 0 AND bucket <= 10
            GROUP BY bucket
            ORDER BY bucket
            """.formatted(dateFilter);

        var rows = dsl.resultQuery(sql).fetch();

        // Bucket definitions matching the UI
        record BucketDef(String label, double minSeconds, double maxSeconds) {}
        var bucketDefs = List.of(
                new BucketDef("< 15 min", 0, 900),
                new BucketDef("15-30 min", 900, 1800),
                new BucketDef("30-60 min", 1800, 3600),
                new BucketDef("1-2 hours", 3600, 7200),
                new BucketDef("2-4 hours", 7_200, 14_400),
                new BucketDef("4-8 hours", 14_400, 28_800),
                new BucketDef("8-24 hours", 28_800, 86_400),
                new BucketDef("1-3 days", 86_400, 259_200),
                new BucketDef("3-7 days", 259_200, 604_800),
                new BucketDef("> 7 days", 604_800, Double.POSITIVE_INFINITY));

        List<ResolutionDurationBucket> result = new ArrayList<>();
        for (var row : rows) {
            Integer bucket = row.get("bucket", Integer.class);
            Long count = row.get("count", Long.class);
            if (bucket != null && count != null && count > 0) {
                int idx = Math.max(0, Math.min(bucket - 1, bucketDefs.size() - 1));
                var def = bucketDefs.get(idx);
                result.add(new ResolutionDurationBucket(
                        def.label,
                        count,
                        def.minSeconds / 60.0,
                        def.maxSeconds == Double.POSITIVE_INFINITY ? Double.POSITIVE_INFINITY : def.maxSeconds / 60.0));
            }
        }
        return result;
    }

    @Override
    public List<WeeklyResolutionTimes> getResolutionTimesByWeek(LocalDate dateFrom, LocalDate dateTo) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "first_open_ts");

        String sql = """
            WITH ticket_durations AS (
                SELECT
                    date_trunc('week', first_open_ts::timestamptz) AS week,
                    EXTRACT(EPOCH FROM business_time_between(
                        first_open_ts::timestamptz,
                        last_closed_ts::timestamptz,
                        'Europe/London'
                    )) AS duration
                FROM aggregated_ticket_data
                WHERE last_closed_ts IS NOT NULL
                  AND first_open_ts IS NOT NULL
                  AND last_closed_ts::timestamptz > first_open_ts::timestamptz
                  %s
            )
            SELECT
                week,
                percentile_cont(0.5) WITHIN GROUP (ORDER BY duration) AS p50,
                percentile_cont(0.75) WITHIN GROUP (ORDER BY duration) AS p75,
                percentile_cont(0.9) WITHIN GROUP (ORDER BY duration) AS p90
            FROM ticket_durations
            WHERE duration IS NOT NULL AND duration > 0
            GROUP BY week
            ORDER BY week
            """.formatted(dateFilter);

        return dsl.resultQuery(sql)
                .fetch(r -> new WeeklyResolutionTimes(
                        r.get("week", Timestamp.class)
                                .toLocalDateTime()
                                .toLocalDate()
                                .format(ISO_DATE),
                        nullToZero(r.get("p50", Double.class)),
                        nullToZero(r.get("p75", Double.class)),
                        nullToZero(r.get("p90", Double.class))));
    }

    @Override
    public UnresolvedTicketAges getUnresolvedTicketAges(LocalDate dateFrom, LocalDate dateTo) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "first_open_ts");

        String sql = """
            WITH ages AS (
                SELECT NOW() - first_open_ts::timestamptz AS age
                FROM aggregated_ticket_data
                WHERE last_closed_ts IS NULL
                  AND first_open_ts IS NOT NULL
                  %s
            )
            SELECT
                percentile_cont(0.5) WITHIN GROUP (ORDER BY age)::text AS p50,
                percentile_cont(0.9) WITHIN GROUP (ORDER BY age)::text AS p90
            FROM ages
            """.formatted(dateFilter);

        var result = dsl.resultQuery(sql).fetchOne();

        if (result == null) {
            return new UnresolvedTicketAges("0 seconds", "0 seconds");
        }
        String p50 = result.get("p50", String.class);
        String p90 = result.get("p90", String.class);
        return new UnresolvedTicketAges(p50 != null ? p50 : "0 seconds", p90 != null ? p90 : "0 seconds");
    }

    @Override
    public IncomingVsResolvedRate getIncomingVsResolvedRate(IncomingVsResolvedQuery query) {
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        LocalDate end = query.dateTo() != null ? query.dateTo() : today;
        List<String> filteredTeams = normalizeTeams(query.teams());
        LocalDate earliestActivity = query.allTime() && query.dateFrom() == null
                ? findEarliestIncomingVsResolvedActivity(end, filteredTeams)
                : null;
        LocalDate start = resolveIncomingVsResolvedStart(query.dateFrom(), query.allTime(), today, earliestActivity);

        if (start == null || start.isAfter(end)) {
            return new IncomingVsResolvedRate(resolveEmptyResultGranularity(query.granularity()), List.of());
        }

        IncomingVsResolvedBucketing bucketing =
                IncomingVsResolvedBucketing.forDateRange(start, end, query.granularity());

        IncomingVsResolvedSqlQuery sqlQuery = buildIncomingVsResolvedSeriesQuery(start, end, filteredTeams, bucketing);

        List<IncomingVsResolved> data = dsl.resultQuery(
                        sqlQuery.sql(), sqlQuery.bindings().toArray())
                .fetch(r -> new IncomingVsResolved(
                        r.get("time_bucket", Timestamp.class).toInstant().toString(),
                        nullToZero(r.get("incoming", Long.class)),
                        nullToZero(r.get("resolved", Long.class))));
        return new IncomingVsResolvedRate(bucketing.granularity(), data);
    }

    static @Nullable LocalDate resolveIncomingVsResolvedStart(
            @Nullable LocalDate dateFrom, boolean allTime, LocalDate today, @Nullable LocalDate earliestActivity) {
        if (!allTime) {
            return dateFrom != null ? dateFrom : today.minusDays(DEFAULT_INCOMING_VS_RESOLVED_LOOKBACK_DAYS);
        }
        if (dateFrom != null) {
            return dateFrom;
        }
        return earliestActivity;
    }

    static Granularity resolveEmptyResultGranularity(IncomingVsResolvedQuery.@Nullable Granularity granularity) {
        if (granularity == IncomingVsResolvedQuery.Granularity.HOUR) {
            return Granularity.HOUR;
        }
        if (granularity == IncomingVsResolvedQuery.Granularity.WEEK) {
            return Granularity.WEEK;
        }
        return Granularity.DAY;
    }

    private List<String> normalizeTeams(@Nullable List<String> teams) {
        if (teams == null) {
            return List.of();
        }
        return teams.stream().filter(team -> team != null && !team.isBlank()).toList();
    }

    private @Nullable LocalDate findEarliestIncomingVsResolvedActivity(LocalDate end, List<String> teams) {
        IncomingVsResolvedSqlQuery sqlQuery = buildEarliestIncomingVsResolvedActivityQuery(end, teams);
        var result =
                dsl.resultQuery(sqlQuery.sql(), sqlQuery.bindings().toArray()).fetchOne();
        return result == null ? null : result.get("activity_date", LocalDate.class);
    }

    static IncomingVsResolvedSqlQuery buildIncomingVsResolvedSeriesQuery(
            LocalDate start, LocalDate end, List<String> teams, IncomingVsResolvedBucketing bucketing) {
        List<Object> bindings = new ArrayList<>();
        String startDate = start.format(ISO_DATE);
        String endDate = end.format(ISO_DATE);

        addDateRangeBindings(bindings, startDate, endDate);
        addDateRangeBindings(bindings, startDate, endDate);
        String incomingTeamFilter = buildTeamFilterClause(bindings, teams);
        addDateRangeBindings(bindings, startDate, endDate);
        String resolvedTeamFilter = buildTeamFilterClause(bindings, teams);

        String sql = """
            WITH time_series AS (
                SELECT generate_series(
                    %s,
                    %s,
                    %s
                ) AS time_bucket
            ),
            incoming_counts AS (
                SELECT
                    %s AS time_bucket,
                    COUNT(DISTINCT query_id) AS count
                FROM aggregated_ticket_data
                WHERE query_posted_ts IS NOT NULL
                  AND query_posted_ts::date >= ?::date
                  AND query_posted_ts::date <= ?::date
                  %s
                GROUP BY %s
            ),
            resolved_counts AS (
                SELECT
                    %s AS time_bucket,
                    COUNT(*) AS count
                FROM aggregated_ticket_data
                WHERE last_closed_ts IS NOT NULL
                  AND last_closed_ts::date >= ?::date
                  AND last_closed_ts::date <= ?::date
                  %s
                GROUP BY %s
            )
            SELECT
                ts.time_bucket,
                COALESCE(ic.count, 0) AS incoming,
                COALESCE(rc.count, 0) AS resolved
            FROM time_series ts
            LEFT JOIN incoming_counts ic ON ts.time_bucket = ic.time_bucket
            LEFT JOIN resolved_counts rc ON ts.time_bucket = rc.time_bucket
            ORDER BY ts.time_bucket
            """.formatted(
                        bucketing.seriesStartExpression("?::date"),
                        bucketing.seriesEndExpression("?::date"),
                        bucketing.interval(),
                        bucketing.incomingTrunc(),
                        incomingTeamFilter,
                        bucketing.incomingTrunc(),
                        bucketing.resolvedTrunc(),
                        resolvedTeamFilter,
                        bucketing.resolvedTrunc());
        return new IncomingVsResolvedSqlQuery(sql, bindings);
    }

    static IncomingVsResolvedSqlQuery buildEarliestIncomingVsResolvedActivityQuery(LocalDate end, List<String> teams) {
        List<Object> bindings = new ArrayList<>();
        String endDate = end.format(ISO_DATE);
        bindings.add(endDate);
        String incomingTeamFilter = buildTeamFilterClause(bindings, teams);
        bindings.add(endDate);
        String resolvedTeamFilter = buildTeamFilterClause(bindings, teams);

        String sql = """
            SELECT MIN(activity_date) AS activity_date
            FROM (
                SELECT query_posted_ts::date AS activity_date
                FROM aggregated_ticket_data
                WHERE query_posted_ts IS NOT NULL
                  AND query_posted_ts::date <= ?::date
                  %s
                UNION ALL
                SELECT last_closed_ts::date AS activity_date
                FROM aggregated_ticket_data
                WHERE last_closed_ts IS NOT NULL
                  AND last_closed_ts::date <= ?::date
                  %s
            ) activity
            """.formatted(incomingTeamFilter, resolvedTeamFilter);
        return new IncomingVsResolvedSqlQuery(sql, bindings);
    }

    private static void addDateRangeBindings(List<Object> bindings, String startDate, String endDate) {
        bindings.add(startDate);
        bindings.add(endDate);
    }

    private static String buildTeamFilterClause(List<Object> bindings, List<String> teams) {
        if (teams.isEmpty()) {
            return "";
        }
        String placeholders = String.join(", ", teams.stream().map(team -> "?").toList());
        bindings.addAll(teams);
        return " AND team_id IN (" + placeholders + ")";
    }

    record IncomingVsResolvedSqlQuery(String sql, List<Object> bindings) {

        IncomingVsResolvedSqlQuery {
            bindings = List.copyOf(bindings);
        }
    }

    record IncomingVsResolvedBucketing(Granularity granularity, String truncUnit, String interval) {

        private static final int LEGACY_DAILY_BUCKET_THRESHOLD_DAYS = 60;
        private static final int MAX_HOURLY_RANGE_DAYS = 4;
        private static final int MAX_DAILY_RANGE_MONTHS = 2;

        static IncomingVsResolvedBucketing forDateRange(LocalDate start, LocalDate end) {
            return start.plusDays(LEGACY_DAILY_BUCKET_THRESHOLD_DAYS).isBefore(end) ? daily() : hourly();
        }

        static IncomingVsResolvedBucketing forDateRange(
                LocalDate start, LocalDate end, IncomingVsResolvedQuery.@Nullable Granularity granularity) {
            if (granularity == null) {
                return forDateRange(start, end);
            }
            return switch (resolveGranularity(start, end, granularity)) {
                case HOUR -> hourly();
                case DAY -> daily();
                case WEEK -> weekly();
                case AUTO -> throw new IllegalStateException("AUTO granularity must be resolved before bucketing");
            };
        }

        private static IncomingVsResolvedBucketing hourly() {
            return new IncomingVsResolvedBucketing(Granularity.HOUR, "hour", "'1 hour'::interval");
        }

        private static IncomingVsResolvedBucketing daily() {
            return new IncomingVsResolvedBucketing(Granularity.DAY, "day", "'1 day'::interval");
        }

        private static IncomingVsResolvedBucketing weekly() {
            return new IncomingVsResolvedBucketing(Granularity.WEEK, "week", "'1 week'::interval");
        }

        private static IncomingVsResolvedQuery.Granularity resolveGranularity(
                LocalDate start, LocalDate end, IncomingVsResolvedQuery.Granularity granularity) {
            if (granularity != IncomingVsResolvedQuery.Granularity.AUTO) {
                return granularity;
            }
            if (!end.isAfter(start.plusDays(MAX_HOURLY_RANGE_DAYS))) {
                return IncomingVsResolvedQuery.Granularity.HOUR;
            }
            if (!end.isAfter(start.plusMonths(MAX_DAILY_RANGE_MONTHS))) {
                return IncomingVsResolvedQuery.Granularity.DAY;
            }
            return IncomingVsResolvedQuery.Granularity.WEEK;
        }

        String incomingTrunc() {
            return truncate("query_posted_ts");
        }

        String resolvedTrunc() {
            return truncate("last_closed_ts");
        }

        String seriesStartExpression(String expression) {
            return truncate(expression);
        }

        String seriesEndExpression(String expression) {
            return truncate("(" + expression + " + interval '1 day' - interval '1 second')");
        }

        private String truncate(String expression) {
            return "date_trunc('" + truncUnit + "', " + expression + "::timestamptz)";
        }
    }

    // ===== Escalation SLAs =====

    /**
     * An escalation ends at its resolution, or at the last interaction of the close that ended it if that came first;
     * no earlier than it opened.
     */
    // The close is matched by log order: a reopen logs its open just after the interaction time a later close uses.
    private static final String ESCALATION_END = """
            GREATEST(ed.open_ts::timestamptz, LEAST(ed.resolved_ts::timestamptz, (
                SELECT tl.date::timestamptz FROM ticket_log tl
                WHERE tl.ticket_id = ed.ticket_id AND tl.event = 'closed' AND tl.id > (
                    SELECT o.id FROM ticket_log o
                    WHERE o.ticket_id = ed.ticket_id AND o.event = 'opened' AND o.date <= ed.open_ts
                    ORDER BY o.date DESC, o.id DESC LIMIT 1)
                ORDER BY tl.id LIMIT 1)))""";

    /** The escalation lifecycle stages, in order. */
    private static final List<String> LIFECYCLE_STAGES =
            List.of("before_escalation", "awaiting_ack", "ack_to_resolved");

    /** The zone whose working hours business durations count. */
    private static final String BUSINESS_ZONE = "'Europe/London'";

    /**
     * Business seconds from a manual escalation opening to its acknowledgement; null when it is not manual, not
     * acknowledged, or acknowledged before it opened.
     */
    private static final String ACK_SECONDS = """
            CASE WHEN ed.source = 'manual' AND ed.ack_ts IS NOT NULL AND ed.ack_ts >= ed.open_ts
                THEN EXTRACT(EPOCH FROM business_time_between(
                    ed.open_ts::timestamptz, ed.ack_ts::timestamptz, %s))
            END""".formatted(BUSINESS_ZONE);

    @Override
    public EscalationRate getEscalationRate(LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam) {
        Granularity granularity = Granularity.dayOrWeekForRange(dateFrom, dateTo);
        String unit = granularity.unit();
        boolean bounded = dateFrom != null && dateTo != null;
        String dateFilter = buildDateFilter(dateFrom, dateTo, "td.first_open_ts");
        // A bounded window fills every bucket in it; an unbounded one spans the buckets that have tickets.
        String seriesStart = bounded ? sqlBucketOf(unit, dateFrom) : "(SELECT MIN(bucket) FROM counts)";
        String seriesEnd = bounded ? sqlBucketOf(unit, dateTo) : "(SELECT MAX(bucket) FROM counts)";
        String escalatedExpression = escalatedTo(escalationTeam);

        // Of the tickets opened in a bucket, how many were ever escalated; buckets with no tickets are 0.
        String sql = """
            WITH cohort AS (
                SELECT
                    date_trunc('%1$s', td.first_open_ts::timestamptz) AS bucket,
                    %5$s AS escalated
                FROM aggregated_ticket_data td
                WHERE td.ticket_id IS NOT NULL
                  AND td.first_open_ts IS NOT NULL
                  %2$s
            ),
            counts AS (
                SELECT
                    bucket,
                    COUNT(*) AS tickets,
                    COUNT(*) FILTER (WHERE escalated) AS escalated_tickets
                FROM cohort
                GROUP BY bucket
            ),
            series AS (
                SELECT generate_series(%3$s, %4$s, '1 %1$s'::interval) AS bucket
            )
            SELECT
                s.bucket,
                COALESCE(c.tickets, 0) AS tickets,
                COALESCE(c.escalated_tickets, 0) AS escalated_tickets
            FROM series s
            LEFT JOIN counts c ON c.bucket = s.bucket
            ORDER BY s.bucket
            """.formatted(unit, dateFilter, seriesStart, seriesEnd, escalatedExpression);

        List<EscalationRatePoint> points = dsl.resultQuery(sql).fetch(r -> {
            long tickets = nullToZero(r.get("tickets", Long.class));
            long escalated = nullToZero(r.get("escalated_tickets", Long.class));
            LocalDate bucket =
                    r.get("bucket", Timestamp.class).toLocalDateTime().toLocalDate();
            // A week starting before the window is labelled from the window's first day.
            LocalDate label = bounded && bucket.isBefore(dateFrom) ? dateFrom : bucket;
            return new EscalationRatePoint(
                    label.format(ISO_DATE), tickets, escalated, tickets == 0 ? 0.0 : (double) escalated / tickets);
        });
        return new EscalationRate(granularity, points);
    }

    /** The start of the bucket holding {@code date}, truncated the same way as the ticket timestamps. */
    private static String sqlBucketOf(String unit, LocalDate date) {
        return "date_trunc('" + unit + "', '" + date.format(ISO_DATE) + "'::date::timestamptz)";
    }

    @Override
    public List<ResolutionByEscalation> getResolutionEscalatedVsNot(
            LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "td.first_open_ts");

        // Both groups end at the ticket's close, which is logged at its last interaction. With a team chosen,
        // "escalated" means escalated to it, and tickets escalated only to other teams are left out.
        String otherTeamsOnly = escalationTeam == null
                ? ""
                : "AND (" + escalatedTo(escalationTeam) + " OR NOT " + escalatedTo(null) + ")";
        String sql = """
            WITH tickets AS (
                SELECT
                    td.first_open_ts::timestamptz AS opened_at,
                    td.last_closed_ts::timestamptz AS resolved_at,
                    %2$s AS escalated
                FROM aggregated_ticket_data td
                WHERE td.status = 'closed'
                  AND td.last_closed_ts IS NOT NULL
                  AND td.first_open_ts IS NOT NULL
                  %1$s
                  %3$s
            ),
            durations AS (
                SELECT
                    escalated,
                    EXTRACT(EPOCH FROM business_time_between(opened_at, resolved_at, 'Europe/London')) AS duration
                FROM tickets
                WHERE resolved_at >= opened_at
            )
            SELECT
                escalated,
                COUNT(*) AS tickets,
                percentile_cont(0.5) WITHIN GROUP (ORDER BY duration) AS p50,
                percentile_cont(0.9) WITHIN GROUP (ORDER BY duration) AS p90
            FROM durations
            WHERE duration IS NOT NULL
            GROUP BY escalated
            ORDER BY escalated DESC
            """.formatted(dateFilter, escalatedTo(escalationTeam), otherTeamsOnly);

        return dsl.resultQuery(sql)
                .fetch(r -> new ResolutionByEscalation(
                        Boolean.TRUE.equals(r.get("escalated", Boolean.class)),
                        nullToZero(r.get("tickets", Long.class)),
                        nullToZero(r.get("p50", Double.class)),
                        nullToZero(r.get("p90", Double.class))));
    }

    @Override
    public List<TeamScorecard> getEscalationTeamScorecard(
            LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "ed.open_ts") + teamFilter(escalationTeam, "ed.team_id");

        // Unresolved escalations count towards the totals but not the percentiles; acks cover manual escalations only.
        String sql = """
            WITH esc AS (
                SELECT
                    ed.team_id,
                    ed.status,
                    CASE WHEN ed.resolved_ts IS NOT NULL
                        THEN EXTRACT(EPOCH FROM business_time_between(ed.open_ts, %1$s, %3$s))
                    END AS resolution,
                    ed.source = 'manual' AND ed.ack_tracked AS tracked,
                    %4$s AS ack
                FROM aggregated_escalation_data ed
                WHERE ed.open_ts IS NOT NULL
                  %2$s
            )
            SELECT
                COALESCE(team_id, 'Unassigned') AS team,
                COUNT(*) AS escalations,
                COUNT(*) FILTER (WHERE status = 'opened') AS open_escalations,
                percentile_cont(0.5) WITHIN GROUP (ORDER BY resolution) AS resolution_p50,
                percentile_cont(0.9) WITHIN GROUP (ORDER BY resolution) AS resolution_p90,
                COUNT(*) FILTER (WHERE tracked) AS tracked_escalations,
                COUNT(ack) AS acknowledged,
                percentile_cont(0.5) WITHIN GROUP (ORDER BY ack) AS ack_p50,
                percentile_cont(0.9) WITHIN GROUP (ORDER BY ack) AS ack_p90
            FROM esc
            GROUP BY team_id
            ORDER BY escalations DESC, team
            """.formatted(ESCALATION_END, dateFilter, BUSINESS_ZONE, ACK_SECONDS);

        return dsl.resultQuery(sql).fetch(r -> {
            long tracked = nullToZero(r.get("tracked_escalations", Long.class));
            long acknowledged = nullToZero(r.get("acknowledged", Long.class));
            return new TeamScorecard(
                    r.get("team", String.class),
                    nullToZero(r.get("escalations", Long.class)),
                    nullToZero(r.get("open_escalations", Long.class)),
                    r.get("resolution_p50", Double.class),
                    r.get("resolution_p90", Double.class),
                    r.get("ack_p50", Double.class),
                    r.get("ack_p90", Double.class),
                    tracked == 0 ? null : (double) acknowledged / tracked);
        });
    }

    @Override
    public List<EscalationTopic> getEscalationTopics(
            LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "ed.open_ts") + teamFilter(escalationTeam, "ed.team_id");

        // Every column covers resolved escalations; the wait, only the manual ones among them.
        String sql = """
            WITH per_escalation AS (
                SELECT
                    ed.tag_ids,
                    CASE WHEN ed.resolved_ts IS NOT NULL
                        THEN EXTRACT(EPOCH FROM business_time_between(ed.open_ts, %1$s, 'Europe/London'))
                    END AS duration,
                    CASE WHEN e.source = 'manual' AND ed.open_ts >= td.first_open_ts
                        THEN EXTRACT(EPOCH FROM business_time_between(
                            td.first_open_ts::timestamptz, ed.open_ts::timestamptz, 'Europe/London'))
                    END AS wait
                FROM aggregated_escalation_data ed
                JOIN escalation e ON e.id = ed.escalation_id
                LEFT JOIN aggregated_ticket_data td ON td.ticket_id = ed.ticket_id
                WHERE ed.open_ts IS NOT NULL
                  AND ed.tag_ids IS NOT NULL
                  %2$s
            ),
            durations AS (
                SELECT tag, pe.duration, pe.wait
                FROM per_escalation pe, unnest(pe.tag_ids) AS tag
            )
            SELECT
                tag,
                COUNT(duration) AS escalations,
                AVG(duration) AS avg_seconds,
                SUM(duration) AS total_seconds,
                AVG(wait) FILTER (WHERE duration IS NOT NULL) AS avg_wait_seconds
            FROM durations
            GROUP BY tag
            HAVING COUNT(duration) > 0
            ORDER BY total_seconds DESC, escalations DESC, tag
            LIMIT 15
            """.formatted(ESCALATION_END, dateFilter);

        return dsl.resultQuery(sql)
                .fetch(r -> new EscalationTopic(
                        r.get("tag", String.class),
                        nullToZero(r.get("escalations", Long.class)),
                        nullToZero(r.get("avg_seconds", Double.class)),
                        nullToZero(r.get("total_seconds", Double.class)),
                        r.get("avg_wait_seconds", Double.class)));
    }

    @Override
    public TimeBeforeEscalation getTimeBeforeEscalation(
            LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam) {
        String dateFilter =
                buildDateFilter(dateFrom, dateTo, "td.first_open_ts") + teamFilter(escalationTeam, "ed.team_id");

        // Wait from ticket opening to its first manual escalation (to the team, if one is chosen), for tickets opened
        // in the window.
        String sql = """
            WITH first_escalation AS (
                SELECT DISTINCT ON (ed.ticket_id) td.first_open_ts, ed.open_ts
                FROM aggregated_escalation_data ed
                JOIN escalation e ON e.id = ed.escalation_id
                JOIN aggregated_ticket_data td ON td.ticket_id = ed.ticket_id
                WHERE ed.open_ts IS NOT NULL
                  AND e.source = 'manual'
                  AND td.first_open_ts IS NOT NULL
                  AND ed.open_ts >= td.first_open_ts
                  %s
                ORDER BY ed.ticket_id, ed.open_ts
            ),
            waits AS (
                SELECT EXTRACT(EPOCH FROM business_time_between(
                    first_open_ts::timestamptz, open_ts::timestamptz, 'Europe/London')) AS wait
                FROM first_escalation
            )
            SELECT
                COUNT(*) AS escalations,
                percentile_cont(0.5) WITHIN GROUP (ORDER BY wait) AS p50,
                percentile_cont(0.9) WITHIN GROUP (ORDER BY wait) AS p90
            FROM waits
            WHERE wait IS NOT NULL
            """.formatted(dateFilter);

        var result = dsl.resultQuery(sql).fetchOne();
        if (result == null) {
            return new TimeBeforeEscalation(0, 0.0, 0.0);
        }
        return new TimeBeforeEscalation(
                nullToZero(result.get("escalations", Long.class)),
                nullToZero(result.get("p50", Double.class)),
                nullToZero(result.get("p90", Double.class)));
    }

    @Override
    public EscalationAckPercentiles getEscalationAckPercentiles(
            LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "ed.open_ts") + teamFilter(escalationTeam, "ed.team_id");

        // Tracked manual escalations opened in the window; those not acknowledged count towards the total only.
        String sql = """
            WITH acks AS (
                SELECT %1$s AS ack, ed.resolved_ts IS NOT NULL AS resolved
                FROM aggregated_escalation_data ed
                WHERE ed.open_ts IS NOT NULL
                  AND ed.source = 'manual'
                  AND ed.ack_tracked
                  %2$s
            )
            SELECT
                COUNT(*) AS total,
                COUNT(ack) AS acknowledged,
                COUNT(*) FILTER (WHERE resolved AND ack IS NULL) AS resolved_without_ack,
                percentile_cont(0.5) WITHIN GROUP (ORDER BY ack) AS p50,
                percentile_cont(0.9) WITHIN GROUP (ORDER BY ack) AS p90
            FROM acks
            """.formatted(ACK_SECONDS, dateFilter);

        var result = dsl.resultQuery(sql).fetchOne();
        if (result == null) {
            return new EscalationAckPercentiles(0, 0, 0, 0.0, 0.0);
        }
        return new EscalationAckPercentiles(
                nullToZero(result.get("acknowledged", Long.class)),
                nullToZero(result.get("total", Long.class)),
                nullToZero(result.get("resolved_without_ack", Long.class)),
                nullToZero(result.get("p50", Double.class)),
                nullToZero(result.get("p90", Double.class)));
    }

    @Override
    public List<LifecycleStage> getEscalationLifecycle(
            LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "ed.open_ts") + teamFilter(escalationTeam, "ed.team_id");

        // Manual escalations opened in the window. Each stage uses only the escalations where both of its ends exist.
        String sql = """
            WITH esc AS (
                SELECT
                    CASE WHEN td.first_open_ts IS NOT NULL AND ed.open_ts >= td.first_open_ts
                        THEN EXTRACT(EPOCH FROM business_time_between(
                            td.first_open_ts::timestamptz, ed.open_ts::timestamptz, %3$s))
                    END AS before_escalation,
                    %4$s AS awaiting_ack,
                    CASE WHEN ed.ack_ts IS NOT NULL AND ed.ack_ts >= ed.open_ts AND ed.resolved_ts IS NOT NULL
                            AND %1$s >= ed.ack_ts
                        THEN EXTRACT(EPOCH FROM business_time_between(ed.ack_ts::timestamptz, %1$s, %3$s))
                    END AS ack_to_resolved
                FROM aggregated_escalation_data ed
                LEFT JOIN aggregated_ticket_data td ON td.ticket_id = ed.ticket_id
                WHERE ed.open_ts IS NOT NULL
                  AND ed.source = 'manual'
                  %2$s
            )
            SELECT stage, ord, COUNT(seconds) AS escalations,
                percentile_cont(0.5) WITHIN GROUP (ORDER BY seconds) AS p50,
                percentile_cont(0.9) WITHIN GROUP (ORDER BY seconds) AS p90
            FROM esc
            CROSS JOIN LATERAL (VALUES
                ('before_escalation', 1, before_escalation),
                ('awaiting_ack', 2, awaiting_ack),
                ('ack_to_resolved', 3, ack_to_resolved)) AS s(stage, ord, seconds)
            GROUP BY stage, ord
            ORDER BY ord
            """.formatted(ESCALATION_END, dateFilter, BUSINESS_ZONE, ACK_SECONDS);

        Map<String, LifecycleStage> byStage = new HashMap<>();
        dsl.resultQuery(sql).forEach(r -> {
            String stage = r.get("stage", String.class);
            byStage.put(
                    stage,
                    new LifecycleStage(
                            stage,
                            nullToZero(r.get("escalations", Long.class)),
                            r.get("p50", Double.class),
                            r.get("p90", Double.class)));
        });
        // Every stage is always listed, in order, so the panel's layout does not depend on the data.
        return LIFECYCLE_STAGES.stream()
                .map(stage -> byStage.getOrDefault(stage, new LifecycleStage(stage, 0, null, null)))
                .toList();
    }

    @Override
    public List<TeamEscalationRate> getEscalationRateByTeam(
            LocalDate dateFrom, LocalDate dateTo, @Nullable String escalationTeam) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "td.first_open_ts");

        // Same cohort as getEscalationRate, grouped by requesting team.
        String sql = """
            WITH cohort AS (
                SELECT
                    td.team_id,
                    %2$s AS escalated
                FROM aggregated_ticket_data td
                WHERE td.ticket_id IS NOT NULL
                  AND td.first_open_ts IS NOT NULL
                  %1$s
            )
            SELECT
                COALESCE(team_id, 'Unassigned') AS team,
                COUNT(*) AS tickets,
                COUNT(*) FILTER (WHERE escalated) AS escalated_tickets
            FROM cohort
            GROUP BY team_id
            HAVING COUNT(*) FILTER (WHERE escalated) > 0
            ORDER BY escalated_tickets DESC, tickets, team
            LIMIT 15
            """.formatted(dateFilter, escalatedTo(escalationTeam));

        return dsl.resultQuery(sql).fetch(r -> {
            long tickets = nullToZero(r.get("tickets", Long.class));
            long escalated = nullToZero(r.get("escalated_tickets", Long.class));
            return new TeamEscalationRate(
                    r.get("team", String.class), tickets, escalated, tickets == 0 ? 0.0 : (double) escalated / tickets);
        });
    }

    // ===== Weekly Trends =====

    @Override
    public List<WeeklyTicketCounts> getWeeklyTicketCounts() {
        return dsl.resultQuery("""
            WITH weeks AS (
                SELECT DISTINCT DATE_TRUNC('week', first_open_ts::timestamptz) AS week
                FROM aggregated_ticket_data
                WHERE first_open_ts IS NOT NULL
            )
            SELECT
                w.week,
                COUNT(DISTINCT CASE WHEN DATE_TRUNC('week', td.first_open_ts::timestamptz) = w.week THEN td.ticket_id END) AS opened,
                COUNT(DISTINCT CASE WHEN DATE_TRUNC('week', td.last_closed_ts::timestamptz) = w.week THEN td.ticket_id END) AS closed,
                COUNT(DISTINCT CASE WHEN DATE_TRUNC('week', ed.open_ts::timestamptz) = w.week THEN ed.escalation_id END) AS escalated,
                COUNT(DISTINCT CASE WHEN td.status = 'stale' AND DATE_TRUNC('week', td.first_open_ts::timestamptz) = w.week THEN td.ticket_id END) AS stale
            FROM weeks w
            LEFT JOIN aggregated_ticket_data td ON 1=1
            LEFT JOIN aggregated_escalation_data ed ON td.ticket_id = ed.ticket_id
            GROUP BY w.week
            ORDER BY w.week
            """)
                .fetch(r -> new WeeklyTicketCounts(
                        r.get("week", Timestamp.class)
                                .toLocalDateTime()
                                .toLocalDate()
                                .format(ISO_DATE),
                        nullToZero(r.get("opened", Long.class)),
                        nullToZero(r.get("closed", Long.class)),
                        nullToZero(r.get("escalated", Long.class)),
                        nullToZero(r.get("stale", Long.class))));
    }

    @Override
    public List<WeeklyComparison> getWeeklyComparison() {
        return dsl.resultQuery("""
            WITH current_week AS (
                SELECT
                    COUNT(DISTINCT CASE WHEN DATE_TRUNC('week', td.first_open_ts::timestamptz) = DATE_TRUNC('week', now()) THEN td.ticket_id END) AS opened,
                    COUNT(DISTINCT CASE WHEN DATE_TRUNC('week', td.last_closed_ts::timestamptz) = DATE_TRUNC('week', now()) THEN td.ticket_id END) AS closed,
                    COUNT(DISTINCT CASE WHEN td.status = 'stale' AND DATE_TRUNC('week', td.first_open_ts::timestamptz) = DATE_TRUNC('week', now()) THEN td.ticket_id END) AS stale,
                    COUNT(DISTINCT CASE WHEN DATE_TRUNC('week', ed.open_ts::timestamptz) = DATE_TRUNC('week', now()) THEN ed.escalation_id END) AS escalated
                FROM aggregated_ticket_data td
                LEFT JOIN aggregated_escalation_data ed ON td.ticket_id = ed.ticket_id
            ),
            last_week AS (
                SELECT
                    COUNT(DISTINCT CASE WHEN DATE_TRUNC('week', td.first_open_ts::timestamptz) = DATE_TRUNC('week', now() - interval '1 week') THEN td.ticket_id END) AS opened,
                    COUNT(DISTINCT CASE WHEN DATE_TRUNC('week', td.last_closed_ts::timestamptz) = DATE_TRUNC('week', now() - interval '1 week') THEN td.ticket_id END) AS closed,
                    COUNT(DISTINCT CASE WHEN td.status = 'stale' AND DATE_TRUNC('week', td.first_open_ts::timestamptz) = DATE_TRUNC('week', now() - interval '1 week') THEN td.ticket_id END) AS stale,
                    COUNT(DISTINCT CASE WHEN DATE_TRUNC('week', ed.open_ts::timestamptz) = DATE_TRUNC('week', now() - interval '1 week') THEN ed.escalation_id END) AS escalated
                FROM aggregated_ticket_data td
                LEFT JOIN aggregated_escalation_data ed ON td.ticket_id = ed.ticket_id
            )
            SELECT 'opened' AS metric, cw.opened AS this_week, lw.opened AS last_week FROM current_week cw, last_week lw
            UNION ALL
            SELECT 'closed' AS metric, cw.closed AS this_week, lw.closed AS last_week FROM current_week cw, last_week lw
            UNION ALL
            SELECT 'stale' AS metric, cw.stale AS this_week, lw.stale AS last_week FROM current_week cw, last_week lw
            UNION ALL
            SELECT 'escalated' AS metric, cw.escalated AS this_week, lw.escalated AS last_week FROM current_week cw, last_week lw
            """).fetch(r -> {
            long thisWeek = nullToZero(r.get("this_week", Long.class));
            long lastWeek = nullToZero(r.get("last_week", Long.class));
            return new WeeklyComparison(r.get("metric", String.class), thisWeek, lastWeek, thisWeek - lastWeek);
        });
    }

    @Override
    public List<TagCount> getTopEscalatedTagsThisWeek() {
        return dsl
                .resultQuery("""
            SELECT
                unnest(ed.tags) AS tag,
                COUNT(*) AS count
            FROM aggregated_escalation_data ed
            INNER JOIN aggregated_ticket_data td ON ed.ticket_id = td.ticket_id
            WHERE DATE_TRUNC('week', ed.open_ts::timestamptz) = DATE_TRUNC('week', now())
              AND ed.tags IS NOT NULL
            GROUP BY tag
            ORDER BY count DESC
            LIMIT 10
            """)
                .fetch(r -> new TagCount(r.get("tag", String.class), nullToZero(r.get("count", Long.class))))
                .stream()
                .filter(tc -> tc.count() > 0)
                .toList();
    }

    @Override
    public List<TagResolutionTime> getResolutionTimeByTag(LocalDate dateFrom, LocalDate dateTo) {
        String dateFilter = buildDateFilter(dateFrom, dateTo, "td.first_open_ts");

        String sql = """
            WITH tag_durations AS (
                SELECT
                    unnest(td.tags) AS tag,
                    EXTRACT(EPOCH FROM business_time_between(
                        td.first_open_ts,
                        td.last_closed_ts,
                        'Europe/London'
                    )) AS duration
                FROM aggregated_ticket_data td
                WHERE td.status = 'closed'
                  AND td.last_closed_ts IS NOT NULL
                  AND td.first_open_ts IS NOT NULL
                  %s
            )
            SELECT
                tag,
                COUNT(*) AS ticket_count,
                percentile_cont(0.5) WITHIN GROUP (ORDER BY duration) AS p50,
                percentile_cont(0.9) WITHIN GROUP (ORDER BY duration) AS p90
            FROM tag_durations
            WHERE duration IS NOT NULL AND duration > 0
            GROUP BY tag
            HAVING COUNT(*) > 0
            ORDER BY p50 DESC
            LIMIT 15
            """.formatted(dateFilter);

        return dsl
                .resultQuery(sql)
                .fetch(r -> new TagResolutionTime(
                        r.get("tag", String.class),
                        nullToZero(r.get("p50", Double.class)),
                        nullToZero(r.get("p90", Double.class))))
                .stream()
                .filter(tr -> tr.p50() > 0 && tr.p90() > 0)
                .toList();
    }

    // ===== Helpers =====

    /**
     * {@code AND <column> = '<team>'}, or nothing for all teams. The controller only passes configured escalation team
     * codes, and jOOQ quotes the value.
     */
    private String teamFilter(@Nullable String escalationTeam, String column) {
        return escalationTeam == null ? "" : " AND " + column + " = " + dsl.renderInlined(DSL.inline(escalationTeam));
    }

    /** Whether the ticket {@code td} was ever escalated, to the given team or, for null, to any team. */
    private String escalatedTo(@Nullable String escalationTeam) {
        String team = escalationTeam == null ? "" : " AND e.team = " + dsl.renderInlined(DSL.inline(escalationTeam));
        return "EXISTS (SELECT 1 FROM escalation e WHERE e.ticket_id = td.ticket_id" + team + ")";
    }

    private String buildDateFilter(LocalDate dateFrom, LocalDate dateTo, String column) {
        if (dateFrom != null && dateTo != null) {
            return "AND " + column + "::date >= '" + dateFrom.format(ISO_DATE) + "'::date " + "AND " + column
                    + "::date <= '" + dateTo.format(ISO_DATE) + "'::date";
        }
        return "";
    }
}
