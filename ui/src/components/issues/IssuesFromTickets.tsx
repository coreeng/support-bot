"use client";

import LoadingSkeleton from "@/components/LoadingSkeleton";
import { Input } from "@/components/ui/input";
import { SingleSelectFilter } from "@/components/ui/single-select-filter";
import { useTeamFilter } from "@/contexts/TeamFilterContext";
import { TEAM_SCOPE } from "@/lib/constants";
import { formatTimeBucketLabel } from "@/lib/dateRange";
import { useEscalationTeams, useLinkedIssues, useTenantTeams } from "@/lib/hooks";
import { useUrlParams } from "@/lib/hooks/useUrlParams";
import type { LinkedIssue } from "@/lib/types";
import { useCallback, useMemo } from "react";
import { Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { escalatedTeamsOf, inScope, teamsOf } from "./issueScope";
import LinkedIssues from "./LinkedIssues";
import { useUrlText } from "./useUrlText";

const DAY_MS = 24 * 60 * 60 * 1000;
// Longer ranges are shown per week, so a sparse trend doesn't turn into a row of single-day spikes.
const MAX_DAILY_BUCKETS = 31;

/** The team a filter applies: the one chosen, none for "All Teams", or the sidebar's when nothing is chosen. */
function applied(chosen: string, fromSidebar: string | undefined): string | undefined {
  return chosen === TEAM_SCOPE.ALL_TEAMS ? undefined : chosen || fromSidebar;
}

/** The options, led by "All Teams" when the filter starts on the sidebar's team, so it can be widened. */
function withAllTeams(options: { label: string; value: string }[], startsOnSidebarTeam: boolean) {
  return startsOnSidebarTeam ? [{ label: "All Teams", value: TEAM_SCOPE.ALL_TEAMS }, ...options] : options;
}

interface TrendPoint {
  period: string;
  tickets: number;
  newIssues: number;
}

/**
 * Issues that support tickets were linked to, as a trend and a list. One row of filters (search, team and escalated-to
 * team) narrows the tiles, the trend and the list together, and lives in the URL so a filtered view can be shared. The
 * filters start on, and show, the sidebar's "View as" team, like the Tickets page: a team that tickets are escalated
 * to starts on Escalated To, any other team on Team. "All Teams", or clearing the filter, shows every team's issues.
 * Home clears them when the user changes the sidebar's team (useHomeTeamFilterReset).
 */
export default function IssuesFromTickets({ dateRange }: { dateRange?: { from?: string; to?: string } }) {
  const { effectiveTeams, hasNoTeamScope, isViewingAllTeams, isViewingAsEscalationTeam } = useTeamFilter();
  // A user with no team is shown none of it, so nothing is fetched.
  const { data: issues, isLoading, error } = useLinkedIssues(dateRange?.from, dateRange?.to, !hasNoTeamScope);
  const { data: tenantTeams } = useTenantTeams();
  const { data: escalationTeams } = useEscalationTeams();
  // An empty team filter follows the sidebar; "All Teams" shows every team. The keys are this tab's own, apart
  // from the Tickets tab's filters on the same page; `team` is the sidebar's.
  const [params, setParams] = useUrlParams({ issueTeam: "", issueEscalatedTo: "", issueSearch: "" });
  const sidebarScope = effectiveTeams[0];
  const teamDefault = isViewingAsEscalationTeam ? undefined : sidebarScope;
  const escalatedToDefault = isViewingAsEscalationTeam ? sidebarScope : undefined;
  const team = applied(params.issueTeam, teamDefault);
  const escalatedTo = applied(params.issueEscalatedTo, escalatedToDefault);
  const writeSearch = useCallback((value: string) => setParams({ issueSearch: value }), [setParams]);
  const [search, setSearch] = useUrlText(params.issueSearch, writeSearch);

  // Offer every registered team, so a team can always find itself, plus any team seen in the data but not registered.
  const teamOptions = useMemo(() => teamChoices((issues ?? []).flatMap(teamsOf), tenantTeams), [issues, tenantTeams]);
  const escalatedToOptions = useMemo(
    () => teamChoices((issues ?? []).flatMap(escalatedTeamsOf), escalationTeams),
    [issues, escalationTeams]
  );
  const scoped = useMemo(
    () => (issues ?? []).filter((issue) => inScope(issue, { team, escalatedTo, search })),
    [issues, team, escalatedTo, search]
  );

  const stats = useMemo(() => {
    const all = scoped;
    const tickets = new Set(all.flatMap((issue) => issue.tickets.map((t) => t.id)));
    return {
      issues: all.length,
      tickets: tickets.size,
      shared: all.filter((issue) => issue.tickets.length > 1).length,
      // The widest impact: the most teams that raised a ticket about the same issue, such as during an outage.
      mostTeams: Math.max(0, ...all.map((issue) => teamsOf(issue).length)),
    };
  }, [scoped]);

  const trend = useMemo(() => buildTrend(scoped, dateRange?.from, dateRange?.to), [scoped, dateRange?.from, dateRange?.to]);

  const heading = (
    <div>
      <h2 className="text-foreground text-base font-semibold">Issues from Tickets</h2>
      <p className="text-muted-foreground text-sm">
        Issues, in any tracker, that support tickets were linked to in the selected period, with the Link Issues button on a ticket in
        Slack.
      </p>
    </div>
  );

  // Like Tickets and Escalations (ADR-003), a user with no team sees no data and no team controls.
  if (hasNoTeamScope) {
    return (
      <div className="space-y-6">
        {heading}
        <div className="border-warning/30 bg-warning/10 text-warning rounded-lg border p-4">
          <p className="font-semibold">No Team Access</p>
          <p className="mt-1 text-sm">You are not assigned to any teams, so issues cannot be displayed.</p>
        </div>
      </div>
    );
  }
  if (isLoading) return <LoadingSkeleton />;
  if (error) {
    return (
      <div className="border-destructive/30 bg-destructive/10 text-destructive rounded-lg border p-4">
        <p className="font-semibold">Error loading issues from tickets</p>
        <p className="mt-1 text-sm">Unable to load linked issues. Please try refreshing the page.</p>
      </div>
    );
  }

  return (
    <div className="space-y-6">
      {heading}

      <div className="flex flex-wrap items-center gap-2">
        <Input
          aria-label="Search issues"
          placeholder="Issue or ticket #"
          value={search}
          onChange={(e) => setSearch(e.target.value)}
          className="h-8 w-[220px]"
        />
        {/* Each filter shows the team it applies, the sidebar's included. Clearing one that started on the sidebar's
            team shows every team, as "All Teams" does. */}
        <SingleSelectFilter
          title="Team"
          value={params.issueTeam || teamDefault}
          onChange={(value) => setParams({ issueTeam: value ?? (teamDefault ? TEAM_SCOPE.ALL_TEAMS : "") })}
          options={withAllTeams(teamOptions, !isViewingAllTeams && !isViewingAsEscalationTeam)}
        />
        <SingleSelectFilter
          title="Escalated To"
          value={params.issueEscalatedTo || escalatedToDefault}
          onChange={(value) => setParams({ issueEscalatedTo: value ?? (escalatedToDefault ? TEAM_SCOPE.ALL_TEAMS : "") })}
          options={withAllTeams(escalatedToOptions, isViewingAsEscalationTeam)}
        />
      </div>

      <div className="grid grid-cols-1 gap-4 md:grid-cols-2 lg:grid-cols-4">
        <StatTile label="Issues Linked" value={stats.issues} />
        <StatTile label="Tickets Linked" value={stats.tickets} />
        <StatTile label="Issues Shared by 2+ Tickets" value={stats.shared} />
        <StatTile label="Most Teams on One Issue" value={stats.mostTeams} />
      </div>

      <div className="bg-card rounded-xl border p-6">
        <h2 className="text-foreground text-base font-semibold">Linking Trend</h2>
        <p className="text-muted-foreground mb-4 text-sm">
          Tickets linked to an issue, and new issues (counted on their first link in the period), per {trend.weekly ? "week" : "day"}.
        </p>
        <div style={{ width: "100%", height: 300 }}>
          <ResponsiveContainer width="100%" height="100%">
            <BarChart data={trend.points} barGap={2}>
              <CartesianGrid strokeDasharray="3 3" stroke="var(--border)" />
              <XAxis
                dataKey="period"
                stroke="var(--border)"
                tick={{ fill: "var(--muted-foreground)", fontSize: 11 }}
                tickFormatter={(period) => formatTimeBucketLabel(String(period), trend.weekly ? "week" : "day")}
              />
              <YAxis allowDecimals={false} stroke="var(--border)" tick={{ fill: "var(--muted-foreground)", fontSize: 11 }} />
              <Tooltip
                contentStyle={{
                  background: "var(--popover)",
                  color: "var(--popover-foreground)",
                  border: "1px solid var(--border)",
                  borderRadius: "8px",
                  boxShadow: "0 4px 12px rgba(0,0,0,0.15)",
                }}
                labelStyle={{ color: "var(--popover-foreground)" }}
                itemStyle={{ color: "var(--popover-foreground)" }}
                cursor={{ stroke: "var(--border)", fill: "var(--accent)" }}
                labelFormatter={(period) => {
                  const label = formatTimeBucketLabel(String(period), trend.weekly ? "week" : "day");
                  return trend.weekly ? `Week of ${label}` : label;
                }}
              />
              <Legend />
              <Bar dataKey="tickets" name="Tickets linked" fill="var(--chart-1)" radius={[4, 4, 0, 0]} />
              <Bar dataKey="newIssues" name="New issues" fill="var(--chart-2)" radius={[4, 4, 0, 0]} />
            </BarChart>
          </ResponsiveContainer>
        </div>
      </div>

      <LinkedIssues issues={scoped} anyLinked={(issues ?? []).length > 0} />
    </div>
  );
}

/** The registered teams and any other team codes as filter choices, labelled from the registry and sorted by label. */
function teamChoices(codes: string[], teams?: { name: string; label?: string }[]) {
  return [...new Set([...(teams ?? []).map((t) => t.name), ...codes])]
    .map((code) => ({ value: code, label: teams?.find((t) => t.name === code)?.label || code }))
    .sort((a, b) => a.label.localeCompare(b.label));
}

/** A plain number tile, the same as the stats tiles at the top of Home. */
function StatTile({ label, value }: { label: string; value: number }) {
  return (
    <div className="bg-card rounded-xl border p-5">
      <p className="text-muted-foreground text-sm font-medium">{label}</p>
      <p className="text-foreground mt-2 font-mono text-3xl font-semibold tracking-tight tabular-nums">{value}</p>
    </div>
  );
}

/**
 * Per UTC day (or per week, Monday first, for ranges over a month): the distinct tickets linked to an issue, and the
 * issues whose first link in the range falls in that period. Every period in the range is present, so gaps show as zero.
 * Links without a valid date are left out rather than breaking the chart.
 */
export function buildTrend(issues: LinkedIssue[], from?: string, to?: string): { weekly: boolean; points: TrendPoint[] } {
  const linked = issues.map((issue) =>
    issue.tickets.flatMap((t) => {
      const day = dayOf(t.linkedAt);
      return day ? [{ id: t.id, day }] : [];
    })
  );
  const linkDays = linked.flat().map((link) => link.day);
  const start = from ?? linkDays.reduce<string | undefined>((min, d) => (!min || d < min ? d : min), undefined);
  const end = to ?? linkDays.reduce<string | undefined>((max, d) => (!max || d > max ? d : max), undefined);
  if (!start || !end || start > end) return { weekly: false, points: [] };

  const weekly = (Date.parse(end) - Date.parse(start)) / DAY_MS + 1 > MAX_DAILY_BUCKETS;
  const periodOf = (day: string) => (weekly ? weekStart(day) : day);

  const buckets = new Map<string, { tickets: Set<string>; newIssues: number }>();
  for (let day = start; day <= end; day = addDays(day, 1)) {
    if (!buckets.has(periodOf(day))) buckets.set(periodOf(day), { tickets: new Set(), newIssues: 0 });
  }
  linked.forEach((links) => {
    links.forEach((link) => buckets.get(periodOf(link.day))?.tickets.add(link.id));
    const firstDay = links.map((link) => link.day).sort()[0];
    const bucket = firstDay ? buckets.get(periodOf(firstDay)) : undefined;
    if (bucket) bucket.newIssues++;
  });

  return {
    weekly,
    points: [...buckets.entries()].map(([period, b]) => ({ period, tickets: b.tickets.size, newIssues: b.newIssues })),
  };
}

function dayOf(instant: string | undefined): string | undefined {
  const time = instant ? Date.parse(instant) : NaN;
  return Number.isNaN(time) ? undefined : new Date(time).toISOString().split("T")[0];
}

function addDays(day: string, days: number): string {
  return new Date(Date.parse(day) + days * DAY_MS).toISOString().split("T")[0];
}

function weekStart(day: string): string {
  const weekday = new Date(Date.parse(day)).getUTCDay(); // 0 = Sunday
  return addDays(day, -((weekday + 6) % 7));
}
