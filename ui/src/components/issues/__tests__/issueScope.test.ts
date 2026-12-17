import type { LinkedIssue } from "@/lib/types";
import { escalatedTeamsOf, inScope, teamsOf } from "../issueScope";

const issue: LinkedIssue = {
  url: "https://example.com/issues/1",
  label: "example.com/issues/1",
  lastLinkedAt: "2026-01-02T10:00:00Z",
  tickets: [
    { id: "1", status: "closed", team: "team-a", linkedAt: "2026-01-01T10:00:00Z", escalatedTo: ["platform"] },
    { id: "2", status: "closed", team: "team-b", linkedAt: "2026-01-02T10:00:00Z", escalatedTo: ["platform", "network"] },
    { id: "3", status: "closed", team: "team-a", linkedAt: "2026-01-02T10:00:00Z" },
    { id: "4", status: "closed", team: null, linkedAt: "2026-01-02T10:00:00Z" },
  ],
};

describe("issueScope", () => {
  it("lists each raising team and each escalated-to team once", () => {
    expect(teamsOf(issue)).toEqual(["team-a", "team-b"]);
    expect(escalatedTeamsOf(issue)).toEqual(["platform", "network"]);
  });

  it("keeps every issue when no team is chosen", () => {
    expect(inScope(issue, {})).toBe(true);
  });

  it("keeps the issue when one of its tickets matches", () => {
    expect(inScope(issue, { team: "team-b" })).toBe(true);
    expect(inScope(issue, { escalatedTo: "network" })).toBe(true);
    expect(inScope(issue, { team: "team-c" })).toBe(false);
  });

  it("finds the issues a ticket is linked to by its number, with or without #", () => {
    expect(inScope(issue, { search: "2" })).toBe(true);
    expect(inScope(issue, { search: " #4 " })).toBe(true);
    expect(inScope(issue, { search: "#9" })).toBe(false);
  });

  it("finds an issue by its label or link, ignoring case", () => {
    expect(inScope(issue, { search: "ISSUES/1" })).toBe(true);
    expect(inScope(issue, { search: "https://example.com" })).toBe(true);
    expect(inScope(issue, { search: "other" })).toBe(false);
  });

  it("needs the search and the teams to match together", () => {
    expect(inScope(issue, { team: "team-b", search: "#2" })).toBe(true);
    expect(inScope(issue, { team: "team-c", search: "#2" })).toBe(false);
  });

  it("needs one ticket to match both teams when both are chosen", () => {
    expect(inScope(issue, { team: "team-b", escalatedTo: "network" })).toBe(true);
    // Team A's tickets were never escalated to network; only Team B's was.
    expect(inScope(issue, { team: "team-a", escalatedTo: "network" })).toBe(false);
  });
});
