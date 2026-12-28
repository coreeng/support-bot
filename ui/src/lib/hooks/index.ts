/**
 * Consolidated hooks for client-side data fetching.
 * All hooks use React Query and call the Next.js API routes.
 */
import type {
  ElevateIntegrityIssue,
  ElevateIntegrityIssueType,
  ElevateJourney,
  ElevatePage,
  ElevatePageRequest,
  ElevateProduct,
  ElevateStatus,
  ElevateUser,
  EscalationTeam,
  LinkedIssue,
  PaginatedEscalations,
  PaginatedTickets,
  SupportMember,
  TicketWithLogs,
} from "@/lib/types";
import type {
  EscalationAckPercentiles,
  EscalationRate,
  EscalationTeamScorecardRow,
  EscalationTopic,
  InFlightPr,
  IncomingVsResolvedRate,
  IncomingVsResolvedRequestGranularity,
  RepoInsights,
  RequestBreakdown,
  ResolutionByEscalation,
  TeamEscalationRate,
  TimeBeforeEscalation,
} from "@/lib/types/dashboard";
import type { DocAnalysisData, DocAnalysisPrompt, DocAnalysisPrompts, DocAnalysisStatus } from "@/lib/types/documentation-analysis";
import type { SummaryData, SummaryStatus, SummaryTeamGroups } from "@/lib/types/summary";
import { keepPreviousData, useMutation, useQuery, useQueryClient, type QueryClient } from "@tanstack/react-query";
import { getCsrfToken, signOut } from "next-auth/react";
import { useState } from "react";

// ===== Shared API Helper =====

// Guard to prevent multiple concurrent 401 redirect sequences
let redirectingToLogin = false;

/**
 * Handle 401 responses by signing out and redirecting to login.
 * Uses a guard to prevent multiple concurrent redirect sequences.
 */
async function handle401(): Promise<never> {
  // Only one redirect sequence should run, even if multiple requests fail concurrently
  if (!redirectingToLogin) {
    redirectingToLogin = true;
    // Capture current pathname before signing out
    const currentPath = window.location.pathname;
    // Sign out to clear expired session
    try {
      await signOut({ redirect: false });
    } catch (e) {
      // Ignore errors from signOut (session might already be expired)
      console.log("SignOut error (expected if session expired):", e);
    }
    // Redirect to login with the current page as callback
    window.location.href = `/login?callbackUrl=${encodeURIComponent(currentPath)}`;
  }
  // Don't throw - let the redirect happen without triggering React Query retries
  return new Promise(() => {}) as never; // Never resolves, navigation will happen
}

export class ApiError extends Error {
  constructor(
    public readonly status: number,
    public readonly reason?: string,
    /** The backend's ProblemDetail `detail`, for the routes that forward it. */
    public readonly detail?: string
  ) {
    super(status === 403 ? "Insufficient permissions" : `API error: ${status}`);
    this.name = "ApiError";
  }
}

export function isApiError(error: unknown, status?: number): error is ApiError {
  return error instanceof ApiError && (status === undefined || error.status === status);
}

interface ApiGetOptions {
  signal?: AbortSignal;
  /** Send the CSRF token: for GETs that have side effects on the backend (see {@link apiFetch}). */
  csrf?: boolean;
}

async function apiGet<T>(path: string, { signal, csrf = false }: ApiGetOptions = {}): Promise<T> {
  const headers = csrf ? { "X-CSRF-Token": (await getCsrfToken()) || "" } : undefined;
  const res = await fetch(`/api${path}`, { signal, headers });
  if (!res.ok) {
    if (res.status === 401) {
      return handle401();
    }
    let reason: string | undefined;
    let detail: string | undefined;
    try {
      const body = (await res.json()) as { code?: string; reason?: string; detail?: string };
      reason = body.code ?? body.reason;
      detail = body.detail;
    } catch {
      // The status code remains sufficient when a proxy returns no JSON body.
    }
    throw new ApiError(res.status, reason, detail);
  }
  return res.json();
}

/**
 * Fetch wrapper that handles CSRF tokens and 401 redirects.
 * Use this for authenticated requests that need CSRF protection.
 *
 * @param path - API path (e.g., '/api/analysis/run')
 * @param options - Fetch options (method, body, etc.)
 * @returns Response object
 */
export async function apiFetch(path: string, options?: RequestInit): Promise<Response> {
  const csrfToken = await getCsrfToken();

  const response = await fetch(path, {
    ...options,
    headers: {
      "X-CSRF-Token": csrfToken || "",
      ...options?.headers,
    },
  });

  if (response.status === 401) {
    await handle401();
  }

  return response;
}

function buildParams(dateFrom?: string, dateTo?: string, escalationTeam?: string): string {
  const params = new URLSearchParams();
  if (dateFrom) params.append("dateFrom", dateFrom);
  if (dateTo) params.append("dateTo", dateTo);
  if (escalationTeam) params.append("escalationTeam", escalationTeam);
  const queryString = params.toString();
  return queryString ? `?${queryString}` : "";
}

type IncomingVsResolvedRateOptions = {
  teams?: string[];
  allTime?: boolean;
  granularity?: IncomingVsResolvedRequestGranularity;
};

type NormalizedIncomingVsResolvedRateOptions = IncomingVsResolvedRateOptions & {
  teams: string[];
};

function normalizeIncomingVsResolvedOptions(options: IncomingVsResolvedRateOptions = {}): NormalizedIncomingVsResolvedRateOptions {
  return {
    ...options,
    teams: options.teams?.filter(Boolean) ?? [],
  };
}

function buildIncomingVsResolvedParams(dateFrom?: string, dateTo?: string, options: IncomingVsResolvedRateOptions = {}): string {
  const params = new URLSearchParams();
  if (dateFrom) params.append("dateFrom", dateFrom);
  if (dateTo) params.append("dateTo", dateTo);
  if (options.allTime) params.append("allTime", "true");
  if (options.granularity) params.append("granularity", options.granularity);
  options.teams?.filter(Boolean).forEach((team) => params.append("teams", team));
  const queryString = params.toString();
  return queryString ? `?${queryString}` : "";
}

// ===== Ticket Hooks =====

export function useTickets(page: number = 0, pageSize: number = 50, from?: string, to?: string) {
  return useQuery<PaginatedTickets>({
    queryKey: ["tickets", page, pageSize, from, to],
    queryFn: async () => {
      const params = new URLSearchParams({
        page: page.toString(),
        pageSize: pageSize.toString(),
      });
      if (from) params.append("dateFrom", from);
      if (to) params.append("dateTo", to);
      return apiGet(`/tickets?${params}`);
    },
  });
}

export function useAllTickets(pageSize: number = 200, from?: string, to?: string, enabled = true) {
  return useQuery<PaginatedTickets>({
    queryKey: ["tickets", "all", pageSize, from, to],
    enabled,
    queryFn: async () => {
      const params = new URLSearchParams({
        page: "0",
        pageSize: pageSize.toString(),
      });
      if (from) params.append("dateFrom", from);
      if (to) params.append("dateTo", to);

      const first = await apiGet<PaginatedTickets>(`/tickets?${params}`);
      const totalPages = first.totalPages ?? 1;

      if (totalPages <= 1) return first;

      const pagesToFetch = [];
      for (let p = 1; p < totalPages; p++) {
        const pageParams = new URLSearchParams({
          page: p.toString(),
          pageSize: pageSize.toString(),
        });
        if (from) pageParams.append("dateFrom", from);
        if (to) pageParams.append("dateTo", to);
        pagesToFetch.push(apiGet<PaginatedTickets>(`/tickets?${pageParams}`));
      }

      const rest = await Promise.all(pagesToFetch);
      const allContent = [...(first.content || []), ...rest.flatMap((res) => res.content || [])] as TicketWithLogs[];

      return {
        page: 0,
        totalPages,
        totalElements: allContent.length,
        content: allContent,
      };
    },
  });
}

export function useTicket(id: string | undefined) {
  return useQuery<TicketWithLogs>({
    queryKey: ["ticket", id],
    queryFn: () => apiGet(`/tickets/${id}`),
    enabled: !!id,
  });
}

export function useLinkedIssues(from?: string, to?: string, enabled = true) {
  return useQuery<LinkedIssue[]>({
    queryKey: ["issue-links", from, to],
    queryFn: () => {
      const params = new URLSearchParams();
      if (from) params.append("dateFrom", from);
      if (to) params.append("dateTo", to);
      return apiGet(`/issue-links?${params}`);
    },
    enabled,
  });
}

// ===== Team Hooks =====

export function useEscalationTeams(enabled: boolean = true) {
  return useQuery<EscalationTeam[]>({
    queryKey: ["team", "ESCALATION"],
    enabled,
    queryFn: () => apiGet("/teams?type=ESCALATION"),
  });
}

export interface Team {
  name: string;
  label?: string;
}

export function useTenantTeams() {
  return useQuery<Team[]>({
    queryKey: ["team", "TENANT"],
    queryFn: () => apiGet("/teams?type=TENANT"),
  });
}

export interface TeamSuggestions {
  suggestedTeams: string[];
  otherTeams: string[];
}

export function useTeamSuggestions(ticketId: number | undefined) {
  return useQuery<TeamSuggestions>({
    queryKey: ["team-suggestions", ticketId],
    queryFn: () => apiGet(`/tickets/${ticketId}/team-suggestions`),
    enabled: !!ticketId,
  });
}

// ===== User Hooks =====

export function useSupportMembers() {
  return useQuery<SupportMember[]>({
    queryKey: ["user", "support"],
    queryFn: () => apiGet("/users/support"),
  });
}

// ===== Assignment Hooks =====

export function useAssignmentEnabled() {
  return useQuery<boolean>({
    queryKey: ["assignment", "enabled"],
    queryFn: async () => {
      const response = await apiGet<{ enabled: boolean }>("/assignment/enabled");
      return response.enabled;
    },
    staleTime: 5 * 60 * 1000,
  });
}

// ===== Escalation Hooks =====

export function useEscalations(pageSize: number = 50) {
  return useQuery<PaginatedEscalations>({
    queryKey: ["escalations", pageSize],
    queryFn: async () => {
      const first = await apiGet<PaginatedEscalations>(`/escalations?page=0&pageSize=${pageSize}`);
      const totalPages = first.totalPages ?? 1;

      if (totalPages <= 1) return first;

      const pagesToFetch = [];
      for (let p = 1; p < totalPages; p++) {
        pagesToFetch.push(apiGet<PaginatedEscalations>(`/escalations?page=${p}&pageSize=${pageSize}`));
      }

      const rest = await Promise.all(pagesToFetch);
      const allContent = [...(first.content || []), ...rest.flatMap((res) => res.content || [])];

      return {
        page: 0,
        totalPages,
        totalElements: allContent.length,
        content: allContent,
      };
    },
  });
}

// ===== Registry & Ratings Hooks =====

export type RatingWeekly = {
  weekStart: string;
  average: number | null;
  count: number | null;
};
export type RatingsResult = {
  average: number | null;
  count: number | null;
  weekly?: RatingWeekly[];
};

export const useRatings = (from?: string, to?: string) => {
  return useQuery({
    queryKey: ["ratings", from, to],
    queryFn: async (): Promise<RatingsResult> => {
      const params = new URLSearchParams();
      if (from) params.append("from", from);
      if (to) params.append("to", to);
      const query = params.toString();
      return apiGet(`/stats/ratings${query ? `?${query}` : ""}`);
    },
  });
};

export type RatingFeedbackItem = {
  rating: number;
  /** Monday of the UTC week the rating was submitted in, as YYYY-MM-DD; exact times are never exposed. */
  weekStart: string;
  feedback: string;
  /** The rated ticket, or null when the submitter didn't link their feedback to the thread. Non-null is what makes feedback "named". */
  ticketId: number | null;
};

/**
 * Follow-up feedback for the date range. The backend widens `from`/`to` to whole UTC weeks (ADR-009),
 * so results can include days just outside the range. Anonymous feedback from the running UTC week is left out,
 * even inside the range.
 */
export const useRatingFeedback = (from?: string, to?: string) => {
  return useQuery({
    queryKey: ["rating-feedback", from, to],
    queryFn: async (): Promise<RatingFeedbackItem[]> => {
      const params = new URLSearchParams();
      if (from) params.append("from", from);
      if (to) params.append("to", to);
      const query = params.toString();
      return apiGet(`/rating/feedback${query ? `?${query}` : ""}`);
    },
    // A 403 is final; retrying would only delay the access message
    retry: shouldRetryTransientFailure,
  });
};

export interface Registry {
  impacts: { label: string; code: string; active?: boolean }[];
  tags: { label: string; code: string; active?: boolean }[];
}

export function useRegistry() {
  return useQuery<Registry>({
    queryKey: ["registry"],
    queryFn: () => apiGet("/registry"),
  });
}

// ===== Dashboard / SLA Hooks =====

export function useFirstResponseDurationDistribution(enabled = true, dateFrom?: string, dateTo?: string) {
  return useQuery<number[]>({
    queryKey: ["firstResponseDurationDistribution", dateFrom, dateTo],
    queryFn: () => apiGet(`/dashboard/first-response-distribution${buildParams(dateFrom, dateTo)}`),
    enabled,
  });
}

export function useFirstResponsePercentiles(enabled = true, dateFrom?: string, dateTo?: string) {
  return useQuery<{ p50: number; p90: number }>({
    queryKey: ["firstResponsePercentiles", dateFrom, dateTo],
    queryFn: () => apiGet(`/dashboard/first-response-percentiles${buildParams(dateFrom, dateTo)}`),
    enabled,
  });
}

export function useUnattendedQueriesCount(enabled = true, dateFrom?: string, dateTo?: string) {
  return useQuery<{ count: number }>({
    queryKey: ["unattendedQueriesCount", dateFrom, dateTo],
    queryFn: () => apiGet(`/dashboard/unattended-queries-count${buildParams(dateFrom, dateTo)}`),
    enabled,
  });
}

export type ResolutionDurationBucket = {
  label: string;
  count: number;
  minMinutes: number;
  maxMinutes: number;
};

export function useTicketResolutionPercentiles(enabled = true, dateFrom?: string, dateTo?: string) {
  return useQuery<{ p50: number; p75: number; p90: number }>({
    queryKey: ["ticketResolutionPercentiles", dateFrom, dateTo],
    queryFn: () => apiGet(`/dashboard/resolution-percentiles${buildParams(dateFrom, dateTo)}`),
    enabled,
  });
}

export function useTicketResolutionDurationDistribution(enabled = true, dateFrom?: string, dateTo?: string) {
  return useQuery<ResolutionDurationBucket[], Error>({
    queryKey: ["ticketResolutionDurationDistribution", dateFrom, dateTo],
    queryFn: () => apiGet(`/dashboard/resolution-duration-distribution${buildParams(dateFrom, dateTo)}`),
    enabled,
  });
}

export function useResolutionTimesByWeek(enabled = true, dateFrom?: string, dateTo?: string) {
  return useQuery<{ week: string; p50: number; p75: number; p90: number }[]>({
    queryKey: ["resolutionTimesByWeek", dateFrom, dateTo],
    queryFn: () => apiGet(`/dashboard/resolution-times-by-week${buildParams(dateFrom, dateTo)}`),
    enabled,
  });
}

export function useUnresolvedTicketAges(enabled = true, dateFrom?: string, dateTo?: string) {
  return useQuery<{ p50: string; p90: string }>({
    queryKey: ["unresolvedTicketAges", dateFrom, dateTo],
    queryFn: () => apiGet(`/dashboard/unresolved-ticket-ages${buildParams(dateFrom, dateTo)}`),
    enabled,
  });
}

export function useIncomingVsResolvedRate(enabled = true, dateFrom?: string, dateTo?: string, options: IncomingVsResolvedRateOptions = {}) {
  const normalizedOptions = normalizeIncomingVsResolvedOptions(options);

  return useQuery<IncomingVsResolvedRate>({
    queryKey: ["incomingVsResolvedRate", dateFrom, dateTo, normalizedOptions],
    queryFn: () => apiGet(`/dashboard/incoming-vs-resolved-rate${buildIncomingVsResolvedParams(dateFrom, dateTo, normalizedOptions)}`),
    enabled,
  });
}

export function useEscalationRate(enabled = true, dateFrom?: string, dateTo?: string, escalationTeam?: string) {
  return useQuery<EscalationRate>({
    queryKey: ["escalationRate", dateFrom, dateTo, escalationTeam],
    queryFn: () => apiGet(`/dashboard/escalation-rate${buildParams(dateFrom, dateTo, escalationTeam)}`),
    enabled,
  });
}

export function useResolutionEscalatedVsNot(enabled = true, dateFrom?: string, dateTo?: string, escalationTeam?: string) {
  return useQuery<ResolutionByEscalation[]>({
    queryKey: ["resolutionEscalatedVsNot", dateFrom, dateTo, escalationTeam],
    queryFn: () => apiGet(`/dashboard/resolution-escalated-vs-not${buildParams(dateFrom, dateTo, escalationTeam)}`),
    enabled,
  });
}

export function useEscalationTeamScorecard(enabled = true, dateFrom?: string, dateTo?: string, escalationTeam?: string) {
  return useQuery<EscalationTeamScorecardRow[]>({
    queryKey: ["escalationTeamScorecard", dateFrom, dateTo, escalationTeam],
    queryFn: () => apiGet(`/dashboard/escalation-team-scorecard${buildParams(dateFrom, dateTo, escalationTeam)}`),
    enabled,
  });
}

export function useEscalationTopics(enabled = true, dateFrom?: string, dateTo?: string, escalationTeam?: string) {
  return useQuery<EscalationTopic[]>({
    queryKey: ["escalationTopics", dateFrom, dateTo, escalationTeam],
    queryFn: () => apiGet(`/dashboard/escalation-topics${buildParams(dateFrom, dateTo, escalationTeam)}`),
    enabled,
  });
}

export function useTimeBeforeEscalation(enabled = true, dateFrom?: string, dateTo?: string, escalationTeam?: string) {
  return useQuery<TimeBeforeEscalation>({
    queryKey: ["timeBeforeEscalation", dateFrom, dateTo, escalationTeam],
    queryFn: () => apiGet(`/dashboard/time-before-escalation${buildParams(dateFrom, dateTo, escalationTeam)}`),
    enabled,
  });
}

/** Whether escalation acknowledgements are captured; the dashboard shows them only then. */
export function useEscalationAckEnabled(enabled = true) {
  return useQuery<boolean>({
    queryKey: ["escalationAckEnabled"],
    queryFn: async () => {
      const response = await apiGet<{ enabled: boolean }>("/dashboard/escalation-ack-enabled");
      return response.enabled;
    },
    enabled,
    staleTime: 5 * 60 * 1000,
  });
}

export function useEscalationAckPercentiles(enabled = true, dateFrom?: string, dateTo?: string, escalationTeam?: string) {
  return useQuery<EscalationAckPercentiles>({
    queryKey: ["escalationAckPercentiles", dateFrom, dateTo, escalationTeam],
    queryFn: () => apiGet(`/dashboard/escalation-ack-percentiles${buildParams(dateFrom, dateTo, escalationTeam)}`),
    enabled,
  });
}

export function useEscalationRateByTeam(enabled = true, dateFrom?: string, dateTo?: string, escalationTeam?: string) {
  return useQuery<TeamEscalationRate[]>({
    queryKey: ["escalationRateByTeam", dateFrom, dateTo, escalationTeam],
    queryFn: () => apiGet(`/dashboard/escalation-rate-by-team${buildParams(dateFrom, dateTo, escalationTeam)}`),
    enabled,
  });
}

export function useWeeklyTicketCounts(enabled = true) {
  return useQuery<{ week: string; opened: number; closed: number; escalated: number; stale: number }[]>({
    queryKey: ["weeklyTicketCounts"],
    queryFn: () => apiGet("/dashboard/weekly-ticket-counts"),
    enabled,
  });
}

export function useWeeklyComparison(enabled = true) {
  return useQuery<{ label: string; thisWeek: number; lastWeek: number; change: number }[]>({
    queryKey: ["weeklyComparison"],
    queryFn: () => apiGet("/dashboard/weekly-comparison"),
    enabled,
  });
}

export function useTopEscalatedTagsThisWeek(enabled = true) {
  return useQuery<{ tag: string; count: number }[]>({
    queryKey: ["topEscalatedTagsThisWeek"],
    queryFn: () => apiGet("/dashboard/top-escalated-tags-this-week"),
    enabled,
  });
}

export function useResolutionTimeByTag(enabled = true, startDate?: string, endDate?: string) {
  return useQuery<{ tag: string; p50: number; p90: number }[]>({
    queryKey: ["resolutionTimeByTag", startDate, endDate],
    queryFn: () => apiGet(`/dashboard/resolution-time-by-tag${buildParams(startDate, endDate)}`),
    enabled,
  });
}

export function useElevateEnabled() {
  return useQuery<boolean>({
    queryKey: ["elevate", "enabled"],
    queryFn: async () => {
      const response = await apiGet<{ enabled: boolean }>("/elevate/enabled");
      return response.enabled;
    },
    staleTime: 5 * 60 * 1000,
  });
}

export function useAnalysisPrompt(enabled: boolean) {
  return useQuery<{ prompt: string }>({
    queryKey: ["analysis", "prompt"],
    queryFn: async () => {
      const response = await apiFetch("/api/analysis/prompt");
      if (!response.ok) {
        let reason: string | undefined;
        try {
          const body = (await response.json()) as { code?: string; reason?: string };
          reason = body.code ?? body.reason;
        } catch {
          // The status code remains sufficient when a proxy returns no JSON body.
        }
        throw new ApiError(response.status, reason);
      }
      return (await response.json()) as { prompt: string };
    },
    enabled,
    // Fail fast: the dialog renders the error state; default retries only prolong the spinner.
    retry: false,
    // GlobalProviders defaults staleTime to 5 minutes; reopening the dialog must show the prompt
    // version currently in use, which can change without a reload
    staleTime: 0,
    gcTime: 0,
  });
}

/**
 * The in-use prompt the summary prose is generated with, for the summary page's prompt dialog.
 * Mirrors {@link useAnalysisPrompt}, including its no-cache behaviour.
 */
export function useSummaryPrompt(enabled: boolean) {
  return useQuery<{ prompt: string }>({
    queryKey: ["summary", "prompt"],
    queryFn: async () => {
      const response = await apiFetch("/api/summary/prompt");
      if (!response.ok) {
        let reason: string | undefined;
        try {
          const body = (await response.json()) as { code?: string; reason?: string };
          reason = body.code ?? body.reason;
        } catch {
          // The status code remains sufficient when a proxy returns no JSON body.
        }
        throw new ApiError(response.status, reason);
      }
      return (await response.json()) as { prompt: string };
    },
    enabled,
    retry: false,
    // The in-use prompt version can change without a reload; always show the current one.
    staleTime: 0,
    gcTime: 0,
  });
}

// ===== Support Summary Hooks =====

/** Polling cadence while the summary backfill runs. */
const SUMMARY_POLL_MS = 3000;

/** Polling stops after this many failed polls in a row; a reload starts it again. */
export const MAX_SUMMARY_POLL_FAILURES = 5;

export function useSummaryEnabled() {
  return useQuery<boolean>({
    queryKey: ["summary", "enabled"],
    queryFn: async () => {
      const response = await apiGet<SummaryStatus>("/summary/enabled");
      return response.enabled;
    },
    staleTime: 5 * 60 * 1000,
  });
}

/**
 * The team groups the Support Summary can be narrowed to, and the noun to call them by. They only
 * change when the backend restarts, so the page refetches them when the backend reports a group it
 * no longer has, rather than often.
 */
export function useSummaryTeamGroups(enabled = true) {
  return useQuery<SummaryTeamGroups>({
    queryKey: ["summary", "team-groups"],
    queryFn: () => apiGet("/summary/team-groups"),
    enabled,
    staleTime: 5 * 60 * 1000,
  });
}

/** The last successful summary reply for a window, as seen by the query's cumulative counters. */
interface LastSummarySuccess {
  window: string;
  dataUpdatedAt: number;
  errorUpdateCount: number;
}

/**
 * Failed polls in a row since the last successful reply for this window. React Query resets its
 * own failure count on every fetch, so this is derived from the cumulative error counter instead.
 */
function pollFailuresSince(
  lastSuccess: LastSummarySuccess,
  window: string,
  counters: { dataUpdatedAt: number; errorUpdateCount: number }
): number {
  if (lastSuccess.window !== window || lastSuccess.dataUpdatedAt !== counters.dataUpdatedAt) return 0;
  return counters.errorUpdateCount - lastSuccess.errorUpdateCount;
}

/**
 * Loads the Support Summary for a window. The request itself triggers the server-side
 * backfill and prose generation, so while the summary section reports `generating` we
 * keep polling until it settles on `ready` or `unavailable`.
 *
 * A failed poll keeps the last reply on screen, so `pollFailures` tells the page how many polls
 * in a row have failed; after `MAX_SUMMARY_POLL_FAILURES` polling stops rather than spinning
 * through an outage.
 */
export function useSummary(from?: string, to?: string, teamGroup?: string, enabled = true) {
  const params = new URLSearchParams();
  if (from) params.append("from", from);
  if (to) params.append("to", to);
  if (teamGroup) params.append("teamGroup", teamGroup);
  const query = params.toString();
  const [lastSuccess, setLastSuccess] = useState<LastSummarySuccess>({ window: query, dataUpdatedAt: 0, errorUpdateCount: 0 });

  const result = useQuery<SummaryData>({
    queryKey: ["summary", from ?? null, to ?? null, teamGroup || null],
    // The request triggers backfill and prose generation on the backend, so it carries the CSRF token.
    queryFn: () => apiGet(`/summary${query ? `?${query}` : ""}`, { csrf: true }),
    enabled,
    refetchInterval: ({ state }) => {
      if (state.data?.summary.state !== "generating") return false;
      return pollFailuresSince(lastSuccess, query, state) < MAX_SUMMARY_POLL_FAILURES ? SUMMARY_POLL_MS : false;
    },
    // The window's figures move as the backfill runs; a stale cache would show the wrong ones.
    staleTime: 0,
    placeholderData: keepPreviousData,
    // A 4xx (bad window, feature off, forbidden) will not fix itself: surface it at once instead of
    // retrying with backoff while the previous window's figures linger on screen.
    retry: shouldRetryTransientFailure,
  });

  const pollFailures = pollFailuresSince(lastSuccess, query, result);
  // A new window or a fresh reply starts the count again from that reply.
  if (lastSuccess.window !== query || lastSuccess.dataUpdatedAt !== result.dataUpdatedAt) {
    setLastSuccess({ window: query, dataUpdatedAt: result.dataUpdatedAt, errorUpdateCount: result.errorUpdateCount });
  }

  return { ...result, pollFailures };
}

// ===== Documentation Analysis Hooks =====

export function useDocAnalysisEnabled() {
  return useQuery<boolean>({
    queryKey: ["documentation-analysis", "enabled"],
    queryFn: async () => {
      const response = await apiGet<DocAnalysisStatus>("/documentation-analysis/enabled");
      return response.enabled;
    },
    staleTime: 5 * 60 * 1000,
  });
}

const DOC_ANALYSIS_PROMPTS_KEY = ["documentation-analysis", "prompts"] as const;

async function apiErrorFrom(response: Response): Promise<ApiError> {
  let reason: string | undefined;
  let detail: string | undefined;
  try {
    const body = (await response.json()) as { code?: string; reason?: string; detail?: string };
    reason = body.code ?? body.reason;
    detail = body.detail;
  } catch {
    // The status code remains sufficient when a proxy returns no JSON body.
  }
  return new ApiError(response.status, reason, detail);
}

/** The prompts the documentation analysis sends, for the page's Prompts dialog. */
export function useDocAnalysisPrompts(enabled: boolean) {
  return useQuery<DocAnalysisPrompts>({
    queryKey: DOC_ANALYSIS_PROMPTS_KEY,
    queryFn: async () => {
      const response = await apiFetch("/api/documentation-analysis/prompts");
      if (!response.ok) throw await apiErrorFrom(response);
      return (await response.json()) as DocAnalysisPrompts;
    },
    enabled,
    retry: false,
    // A save is refused unless it names the version in use, so the dialog must open on the current
    // one, and the text must not change under whoever is editing it.
    staleTime: 0,
    gcTime: 0,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
  });
}

/**
 * Puts new text in use for a prompt. `version` is the one the text was written against: the save
 * is refused with a 409 when someone else has saved the prompt since.
 */
export function useSaveDocAnalysisPrompt() {
  const queryClient = useQueryClient();
  return useMutation<DocAnalysisPrompt, Error, DocAnalysisPrompt>({
    mutationFn: async ({ key, version, content }) => {
      const response = await apiFetch(`/api/documentation-analysis/prompts/${encodeURIComponent(key)}`, {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ version, content }),
      });
      if (!response.ok) throw await apiErrorFrom(response);
      return (await response.json()) as DocAnalysisPrompt;
    },
    onSuccess: (saved) => {
      queryClient.setQueryData<DocAnalysisPrompts>(
        DOC_ANALYSIS_PROMPTS_KEY,
        (current) => current && { ...current, prompts: current.prompts.map((prompt) => (prompt.key === saved.key ? saved : prompt)) }
      );
    },
  });
}

/**
 * Loads every window on screen again. Results made under a prompt that has been replaced are no
 * longer current, so this is what starts the run that classifies the window again.
 */
export function reloadDocAnalysisWindows(queryClient: QueryClient) {
  return queryClient.invalidateQueries({
    predicate: ({ queryKey }) => queryKey[0] === "documentation-analysis" && queryKey.length === 3,
  });
}

/** The gap between Documentation Analysis polls while a run moves; it doubles while it does not. */
const DOC_ANALYSIS_POLL_MS = 3000;
const DOC_ANALYSIS_MAX_POLL_MS = 30_000;

/**
 * Polling stops after this long without progress. At the default `call-timeout` of 5 minutes one
 * ticket takes at worst about 22 minutes with `context-mode: whole` (four calls and the 85 seconds of
 * waits between them) and about 27 with `routed` (five calls: a routing call succeeds at most once
 * per ticket, as retries reuse its answer), plus its thread fetches. A run that is still working
 * moves within this; a run held by another instance, or a leftover lock, may never.
 */
export const DOC_ANALYSIS_STALL_MS = 40 * 60 * 1000;

/** The run's progress as last seen for a window, and since when it has not moved. */
interface DocAnalysisProgressSeen {
  window: string;
  progress: string;
  since: number;
  dataUpdatedAt: number;
  unchangedPolls: number;
}

/** What tells one poll's run from the last: its state and, for an active run, how far it is. */
function runProgress(data: DocAnalysisData | undefined): string {
  if (!data) return "";
  const { state, progress } = data.run;
  return progress ? `${state}:${progress.from}:${progress.to}:${progress.done}:${progress.total}` : state;
}

/**
 * Loads the Documentation Analysis for a window. The request itself may start a run over the
 * window, so while a run is active, for this window or another, it keeps polling: results appear
 * as they are saved, and a window held up by another run starts once that run ends.
 *
 * Each poll fetches the whole window, so polls are 3 seconds apart while the run moves, the gap
 * doubles up to 30 seconds while it does not, and polling stops (`stalled`) after
 * `DOC_ANALYSIS_STALL_MS` without progress. It also stops after `MAX_SUMMARY_POLL_FAILURES` failed
 * polls in a row, as `useSummary`'s does.
 */
export function useDocAnalysis(from: string, to: string, enabled = true) {
  const query = new URLSearchParams({ from, to }).toString();
  const [lastSuccess, setLastSuccess] = useState<LastSummarySuccess>({ window: query, dataUpdatedAt: 0, errorUpdateCount: 0 });
  const [seen, setSeen] = useState<DocAnalysisProgressSeen>({ window: query, progress: "", since: 0, dataUpdatedAt: 0, unchangedPolls: 0 });

  const result = useQuery<DocAnalysisData>({
    queryKey: ["documentation-analysis", from, to],
    queryFn: async () => {
      const data: DocAnalysisData = await apiGet(`/documentation-analysis?${query}`, { csrf: true });
      // An API one release behind this page sends no gaps.
      return { ...data, gaps: data.gaps ?? [] };
    },
    enabled,
    refetchInterval: ({ state }) => {
      const run = state.data?.run.state;
      if (run !== "running" && run !== "busy") return false;
      if (pollFailuresSince(lastSuccess, query, state) >= MAX_SUMMARY_POLL_FAILURES) return false;
      if (seen.window !== query || seen.progress !== runProgress(state.data)) return DOC_ANALYSIS_POLL_MS;
      if (state.dataUpdatedAt - seen.since >= DOC_ANALYSIS_STALL_MS) return false;
      // This reply may not have been counted yet: the count moves on when the page next renders.
      const unchangedPolls = seen.unchangedPolls + (state.dataUpdatedAt !== seen.dataUpdatedAt ? 1 : 0);
      return Math.min(DOC_ANALYSIS_MAX_POLL_MS, DOC_ANALYSIS_POLL_MS * 2 ** unchangedPolls);
    },
    staleTime: 0,
    // A request may start a paid run, so only opening the page, choosing a window and the polling
    // above ask: a tab shown again or a network that comes back does not.
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
    placeholderData: keepPreviousData,
    retry: shouldRetryTransientFailure,
  });

  const pollFailures = pollFailuresSince(lastSuccess, query, result);
  if (lastSuccess.window !== query || lastSuccess.dataUpdatedAt !== result.dataUpdatedAt) {
    setLastSuccess({ window: query, dataUpdatedAt: result.dataUpdatedAt, errorUpdateCount: result.errorUpdateCount });
  }

  // Count only from this window's own replies since it was chosen: placeholder data is another
  // window's (its dataUpdatedAt is 0) and cached data may be old, so either would read as a long stall.
  const fresh = !result.isPlaceholderData && result.isFetchedAfterMount;
  const progress = fresh ? runProgress(result.data) : "";
  if (seen.window !== query || seen.progress !== progress) {
    setSeen({ window: query, progress, since: result.dataUpdatedAt, dataUpdatedAt: result.dataUpdatedAt, unchangedPolls: 0 });
  } else if (seen.dataUpdatedAt !== result.dataUpdatedAt) {
    setSeen({ ...seen, dataUpdatedAt: result.dataUpdatedAt, unchangedPolls: seen.unchangedPolls + 1 });
  }
  const runActive = result.data?.run.state === "running" || result.data?.run.state === "busy";
  const stalled =
    runActive && fresh && seen.window === query && seen.progress === progress && result.dataUpdatedAt - seen.since >= DOC_ANALYSIS_STALL_MS;

  return { ...result, pollFailures, stalled };
}

export function useTenantInsightsEnabled() {
  return useQuery<boolean>({
    queryKey: ["tenant-insights", "enabled"],
    queryFn: async () => {
      const response = await apiGet<{ enabled: boolean }>("/tenant-insights/enabled");
      return response.enabled;
    },
    staleTime: 5 * 60 * 1000,
  });
}

export function useTenantInsightsStats(dateFrom?: string, dateTo?: string, enabled = true) {
  return useQuery<RepoInsights[]>({
    queryKey: ["tenant-insights", "stats", dateFrom, dateTo],
    queryFn: () => apiGet(`/tenant-insights/stats${buildParams(dateFrom, dateTo)}`),
    enabled,
    staleTime: 5 * 60 * 1000,
  });
}

export function useRequestBreakdown(dateFrom?: string, dateTo?: string, enabled = true) {
  return useQuery<RequestBreakdown>({
    queryKey: ["tenant-insights", "request-breakdown", dateFrom, dateTo],
    queryFn: () => apiGet(`/tenant-insights/request-breakdown${buildParams(dateFrom, dateTo)}`),
    enabled,
    staleTime: 5 * 60 * 1000,
  });
}

export function useInFlightPrs(team?: string) {
  const params = new URLSearchParams();
  if (team) params.append("team", team);
  const query = params.toString();
  return useQuery<InFlightPr[]>({
    queryKey: ["tenant-insights", "in-flight-prs", team],
    queryFn: () => apiGet(`/tenant-insights/in-flight-prs${query ? `?${query}` : ""}`),
    staleTime: 60 * 1000,
  });
}

// ===== Elevate Hooks =====

export function useElevateStatus() {
  return useQuery<ElevateStatus>({
    queryKey: ["elevate", "status"],
    queryFn: ({ signal }) => apiGet("/elevate/status", { signal }),
    staleTime: 30 * 1000,
  });
}

const ELEVATE_PAGE_SIZE = 20;

function elevatePageParams(request: ElevatePageRequest) {
  const params = new URLSearchParams({
    snapshotVersion: request.snapshotVersion,
    page: String(request.page ?? 0),
    pageSize: String(request.pageSize ?? ELEVATE_PAGE_SIZE),
  });
  if (request.query?.trim()) params.set("query", request.query.trim());
  if (request.exactId?.trim()) params.set("exactId", request.exactId.trim());
  if (request.relationship && request.relationship !== "all") params.set("relationship", request.relationship);
  if (request.sort) params.set("sort", request.sort);
  if (request.direction) params.set("direction", request.direction);
  return params.toString();
}

function elevateQueryOptions<T>(queryKey: readonly unknown[], path: string, enabled: boolean, retainPreviousData = false) {
  return {
    queryKey,
    queryFn: ({ signal }: { signal: AbortSignal }) => apiGet<T>(path, { signal }),
    enabled,
    placeholderData: retainPreviousData ? keepPreviousData : undefined,
    staleTime: 30 * 1000,
    retry: shouldRetryElevateQuery,
  };
}

/**
 * Retries network failures, 429s and 5xx answers at most twice; any other 4xx is final and is
 * surfaced immediately.
 */
export function shouldRetryTransientFailure(failureCount: number, error: Error) {
  if (failureCount >= 2) return false;
  if (!isApiError(error)) return true;
  return error.status === 429 || error.status >= 500;
}

export const shouldRetryElevateQuery = shouldRetryTransientFailure;

export function useElevateProducts(request: ElevatePageRequest, enabled = true) {
  const params = elevatePageParams(request);
  return useQuery<ElevatePage<ElevateProduct>>(
    elevateQueryOptions(
      [
        "elevate",
        "products",
        request.snapshotVersion,
        request.page ?? 0,
        request.pageSize ?? ELEVATE_PAGE_SIZE,
        request.query ?? "",
        request.exactId ?? "",
        request.relationship ?? "all",
        request.sort ?? "name",
        request.direction ?? "asc",
      ],
      `/elevate/products?${params}`,
      enabled && Boolean(request.snapshotVersion),
      true
    )
  );
}

export function useElevateProduct(productId: string, snapshotVersion: string, enabled = true) {
  return useQuery<ElevateProduct>(
    elevateQueryOptions(
      ["elevate", "product", snapshotVersion, productId],
      `/elevate/products/${encodeURIComponent(productId)}?snapshotVersion=${encodeURIComponent(snapshotVersion)}`,
      enabled && Boolean(productId && snapshotVersion)
    )
  );
}

export function useElevateProductJourneys(productId: string, request: ElevatePageRequest, enabled = true) {
  const params = elevatePageParams(request);
  return useQuery<ElevatePage<ElevateJourney>>(
    elevateQueryOptions(
      [
        "elevate",
        "product-journeys",
        request.snapshotVersion,
        productId,
        request.page ?? 0,
        request.pageSize ?? ELEVATE_PAGE_SIZE,
        request.query ?? "",
        request.exactId ?? "",
        request.relationship ?? "all",
        request.sort ?? "name",
        request.direction ?? "asc",
      ],
      `/elevate/products/${encodeURIComponent(productId)}/journeys?${params}`,
      enabled && Boolean(productId && request.snapshotVersion),
      true
    )
  );
}

export function useElevateProductUsers(productId: string, request: ElevatePageRequest, enabled = true) {
  const params = elevatePageParams(request);
  return useQuery<ElevatePage<ElevateUser>>(
    elevateQueryOptions(
      [
        "elevate",
        "product-users",
        request.snapshotVersion,
        productId,
        request.page ?? 0,
        request.pageSize ?? ELEVATE_PAGE_SIZE,
        request.query ?? "",
        request.exactId ?? "",
        request.relationship ?? "all",
        request.sort ?? "name",
        request.direction ?? "asc",
      ],
      `/elevate/products/${encodeURIComponent(productId)}/users?${params}`,
      enabled && Boolean(productId && request.snapshotVersion),
      true
    )
  );
}

export function useElevateJourney(journeyId: string, snapshotVersion: string, enabled = true) {
  return useQuery<ElevateJourney>(
    elevateQueryOptions(
      ["elevate", "journey", snapshotVersion, journeyId],
      `/elevate/journeys/${encodeURIComponent(journeyId)}?snapshotVersion=${encodeURIComponent(snapshotVersion)}`,
      enabled && Boolean(journeyId && snapshotVersion)
    )
  );
}

export function useElevateJourneyUsers(journeyId: string, request: ElevatePageRequest, enabled = true) {
  const params = elevatePageParams(request);
  return useQuery<ElevatePage<ElevateUser>>(
    elevateQueryOptions(
      [
        "elevate",
        "journey-users",
        request.snapshotVersion,
        journeyId,
        request.page ?? 0,
        request.pageSize ?? ELEVATE_PAGE_SIZE,
        request.query ?? "",
        request.exactId ?? "",
        request.relationship ?? "all",
        request.sort ?? "name",
        request.direction ?? "asc",
      ],
      `/elevate/journeys/${encodeURIComponent(journeyId)}/users?${params}`,
      enabled && Boolean(journeyId && request.snapshotVersion),
      true
    )
  );
}

export function useElevateUser(userId: string, snapshotVersion: string, enabled = true) {
  return useQuery<ElevateUser>(
    elevateQueryOptions(
      ["elevate", "user", snapshotVersion, userId],
      `/elevate/users/${encodeURIComponent(userId)}?snapshotVersion=${encodeURIComponent(snapshotVersion)}`,
      enabled && Boolean(userId && snapshotVersion)
    )
  );
}

export function useElevateUserJourneys(userId: string, request: ElevatePageRequest, enabled = true) {
  const params = elevatePageParams(request);
  return useQuery<ElevatePage<ElevateJourney>>(
    elevateQueryOptions(
      [
        "elevate",
        "user-journeys",
        request.snapshotVersion,
        userId,
        request.page ?? 0,
        request.pageSize ?? ELEVATE_PAGE_SIZE,
        request.query ?? "",
        request.exactId ?? "",
        request.relationship ?? "all",
        request.sort ?? "name",
        request.direction ?? "asc",
      ],
      `/elevate/users/${encodeURIComponent(userId)}/journeys?${params}`,
      enabled && Boolean(userId && request.snapshotVersion),
      true
    )
  );
}

export function useElevateIntegrity(request: ElevatePageRequest & { type?: "all" | ElevateIntegrityIssueType }, enabled = true) {
  const params = new URLSearchParams(elevatePageParams(request));
  if (request.type && request.type !== "all") params.set("type", request.type);
  return useQuery<ElevatePage<ElevateIntegrityIssue>>(
    elevateQueryOptions(
      [
        "elevate",
        "integrity",
        request.snapshotVersion,
        request.page ?? 0,
        request.pageSize ?? ELEVATE_PAGE_SIZE,
        request.query ?? "",
        request.type ?? "all",
        request.sort ?? "name",
        request.direction ?? "asc",
      ],
      `/elevate/integrity?${params}`,
      enabled && Boolean(request.snapshotVersion),
      true
    )
  );
}
