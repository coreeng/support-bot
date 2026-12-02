// src/lib/types/dashboard.ts

/**
 * Type definitions for dashboard API responses
 */

export interface DashboardPercentiles {
  p50: number;
  p90: number;
}

export interface DashboardPercentilesWithP75 extends DashboardPercentiles {
  p75: number;
}

export interface UnattendedQueriesCount {
  count: number;
}

export interface ResolutionTimesByWeek {
  week: string;
  p50: number;
  p75: number;
  p90: number;
}

export interface UnresolvedTicketAges {
  p50: string;
  p90: string;
}

export type IncomingVsResolvedGranularity = "HOUR" | "DAY" | "WEEK";

export type IncomingVsResolvedRequestGranularity = "AUTO" | IncomingVsResolvedGranularity;

export interface IncomingVsResolvedRatePoint {
  [key: string]: string | number;
  time: string;
  incoming: number;
  resolved: number;
}

export interface IncomingVsResolvedRate {
  granularity: IncomingVsResolvedGranularity;
  data: IncomingVsResolvedRatePoint[];
}

export type EscalationRateGranularity = "DAY" | "WEEK";

/** Of the tickets opened in a bucket, how many were escalated. `rate` is a fraction in [0, 1]. */
export interface EscalationRatePoint {
  date: string;
  tickets: number;
  escalatedTickets: number;
  rate: number;
}

export interface EscalationRate {
  granularity: EscalationRateGranularity;
  data: EscalationRatePoint[];
}

/** Resolution percentiles in seconds for escalated or never-escalated closed tickets. */
export interface ResolutionByEscalation {
  escalated: boolean;
  tickets: number;
  p50: number;
  p90: number;
}

/** Per receiving team. Resolution percentiles are in seconds, null when nothing is resolved yet. */
export interface EscalationTeamScorecardRow {
  team: string;
  escalations: number;
  open: number;
  resolutionP50: number | null;
  resolutionP90: number | null;
  /** Manual escalations only; null when none is acknowledged. */
  ackP50: number | null;
  ackP90: number | null;
  /** Share of the team's tracked manual escalations that were acknowledged, in [0, 1]; null when it has none. */
  acknowledgedPct: number | null;
}

/** Escalation tag ranked by total seconds spent in escalation (resolved escalations only). */
export interface EscalationTopic {
  /** Tag code; the label comes from the registry. */
  tag: string;
  escalations: number;
  avgSeconds: number;
  totalSeconds: number;
  /** Average seconds tickets waited before these escalations (manual only); null when there are none. */
  avgWaitSeconds: number | null;
}

/** Time from ticket opening to its first manual escalation. */
export interface TimeBeforeEscalation {
  escalations: number;
  p50: number;
  p90: number;
}

/** Seconds from a manual escalation opening to the escalated team's first response; percentiles are 0 when none is acknowledged. */
export interface EscalationAckPercentiles {
  acknowledged: number;
  total: number;
  /** Resolved with no acknowledgement. */
  resolvedWithoutAck: number;
  p50: number;
  p90: number;
}

export type LifecycleStageName = "before_escalation" | "awaiting_ack" | "ack_to_resolved";

/** One stage of a manual escalation's life; `escalations` counts those where both ends of the stage exist. */
export interface LifecycleStage {
  stage: LifecycleStageName;
  escalations: number;
  p50: number | null;
  p90: number | null;
}

/** Share of a requesting team's tickets opened in the range that were escalated. `rate` is a fraction in [0, 1]. */
export interface TeamEscalationRate {
  team: string;
  tickets: number;
  escalatedTickets: number;
  rate: number;
}

export interface WeeklyTicketCounts {
  week: string;
  opened: number;
  closed: number;
  escalated: number;
  stale: number;
}

export interface WeeklyComparisonMetric {
  label: string;
  thisWeek: number;
  lastWeek: number;
  change: number;
}

export interface TopEscalatedTag {
  tag: string;
  count: number;
}

export interface ResolutionTimeByTag {
  tag: string;
  p50: number;
  p90: number;
}

/**
 * Per-repository PR insights from /tenant-insights/pr-stats
 */
export interface RepoInsights {
  repo: string;
  owningTeam: string;
  prCount: number;
  openCount: number;
  escalatedCount: number;
  breachedCount: number;
  p50Seconds: number;
  p90Seconds: number;
  p99Seconds: number;
  /** Whether this repo is currently SLA-tracked according to present-day backend config.
   *  Decoupled from the historical metrics in this same row: the backend overrides the stored
   *  per-PR `has_sla` aggregate with the current SLA config on the `/pr-stats` path, so:
   *    - a repo reconfigured SLA → no-SLA (or removed from config) ships hasSla=false even when
   *      breachedCount > 0 from historical SLA'd rows;
   *    - a repo newly added to SLA config ships hasSla=true even when every stored row was
   *      tracked without an SLA.
   *  UI rule: when false, hide/suppress the Breached column for this row, but do NOT assume
   *  breachedCount is zero on the wire.
   *  Optional at the type level to stay safe under API/UI version skew; callers should treat
   *  `undefined` as "unknown" rather than collapsing to "no SLA". */
  hasSla?: boolean;
}

/**
 * Support-request funnel from /tenant-insights/request-breakdown: total support requests, how many
 * had a PR, and how many of those PR tickets needed a manual engineer escalation.
 */
export interface RequestBreakdown {
  totalSupportTickets: number;
  totalPrTickets: number;
  interventionPrTickets: number;
}

/**
 * A single in-flight (currently open) pull request returned by
 * /tenant-insights/in-flight-prs
 */
export interface InFlightPr {
  githubRepo: string;
  prNumber: number;
  prUrl: string;
  status: string;
  waitingOn: string;
  prCreatedAt: string;
  slaDeadline: string | null;
  slaRemainingSeconds: number | null;
  lastReviewAt: string | null;
  owningTeam: string;
  owningTeamLabel: string;
  ticketChannelId: string;
  ticketQueryTs: string;
  escalatedAt: string | null;
  /** Whether this PR was created under an SLA (per-row truth, authoritative at row granularity —
   *  unlike RepoInsights.hasSla, which reflects present-day repo config). The backend does NOT
   *  enforce a consistency invariant between hasSla and the (slaDeadline, slaRemainingSeconds)
   *  pair: UI consumers must tolerate every combination and classify them explicitly.
   *  Expected combinations (healthy):
   *    - hasSla=false, slaDeadline=null, slaRemainingSeconds=null → No SLA.
   *    - hasSla=true,  slaDeadline set,  slaRemainingSeconds=null → Active SLA.
   *    - hasSla=true,  slaDeadline=null, slaRemainingSeconds set  → Paused (tenant turn).
   *  Tolerated-but-anomalous (may appear under data drift):
   *    - hasSla=true,  both null → "SLA data missing" — surface as a distinct badge, not as
   *      "No SLA" (which would hide the anomaly).
   *    - hasSla=false with either SLA field set → treat as No SLA and warn.
   *  Optional at the type level to stay safe under API/UI version skew; callers should treat
   *  `undefined` as "unknown" rather than collapsing to "no SLA". */
  hasSla?: boolean;
}

/**
 * Histogram data point for distribution charts
 */
export interface HistogramBin {
  range: string;
  count: number;
}

/**
 * Date range filter parameters
 */
export interface DateRangeFilter {
  dateFrom?: string;
  dateTo?: string;
}

/**
 * Date filter mode options
 */
export type DateFilterMode = "week" | "month" | "year" | "custom";
