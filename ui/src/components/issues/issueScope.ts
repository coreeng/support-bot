import { normalizeTeamKey } from "@/lib/teamUtils";
import type { LinkedIssue } from "@/lib/types";

/** Narrows the issues by the team that raised a ticket, the team it was escalated to, and a search; all optional. */
export interface IssueScope {
  team?: string;
  escalatedTo?: string;
  search?: string;
}

/** The distinct teams whose tickets are linked to the issue. */
export function teamsOf(issue: LinkedIssue): string[] {
  return [...new Set(issue.tickets.map((t) => t.team).filter((t): t is string => !!t))];
}

/** The distinct teams that the issue's tickets were escalated to. */
export function escalatedTeamsOf(issue: LinkedIssue): string[] {
  return [...new Set(issue.tickets.flatMap((t) => t.escalatedTo ?? []))];
}

/**
 * Whether the issue matches the scope: one of its tickets must match both teams, and the issue the search. The issue
 * is then shown whole, with every ticket linked to it, so a team still sees how widely its issue reaches.
 */
export function inScope(issue: LinkedIssue, { team, escalatedTo, search }: IssueScope): boolean {
  return (
    issue.tickets.some(
      (t) => (!team || normalizeTeamKey(t.team) === normalizeTeamKey(team)) && (!escalatedTo || (t.escalatedTo ?? []).includes(escalatedTo))
    ) && matchesSearch(issue, search ?? "")
  );
}

/**
 * Whether the issue matches the search: a ticket number (with or without #) finds the issues that ticket is linked
 * to, and any other text is looked for in the issue's label and link.
 */
function matchesSearch(issue: LinkedIssue, search: string): boolean {
  const query = search.trim().replace(/^#/, "").toLowerCase();
  if (!query) return true;
  return issue.tickets.some((t) => t.id === query) || issue.label.toLowerCase().includes(query) || issue.url.toLowerCase().includes(query);
}
