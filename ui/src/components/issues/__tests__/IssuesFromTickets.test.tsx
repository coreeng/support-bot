import { clearMockUrlParamsInitial, useMockUrlParams as mockUseUrlParams, setMockUrlParamsInitial } from "@/test-utils/mock-url-params";
import { fireEvent, render, screen, within } from "@testing-library/react";
import * as hooks from "../../../lib/hooks";
import type { LinkedIssue } from "../../../lib/types";
import IssuesFromTickets, { buildTrend } from "../IssuesFromTickets";

jest.mock("../../../lib/hooks");
jest.mock("../../../lib/hooks/useUrlParams", () => ({
  ...jest.requireActual("../../../lib/hooks/useUrlParams"),
  useUrlParams: mockUseUrlParams,
}));
jest.mock("../../../contexts/TeamFilterContext", () => ({ useTeamFilter: jest.fn() }));
jest.mock("../LinkedIssues", () => ({
  __esModule: true,
  default: ({ issues, anyLinked }: { issues: { label: string }[]; anyLinked: boolean }) => (
    <div data-testid="linked-issues" data-any-linked={String(anyLinked)}>
      {issues.map((issue) => issue.label).join(", ")}
    </div>
  ),
}));
jest.mock("recharts", () => ({
  ResponsiveContainer: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
  BarChart: ({ children }: { children: React.ReactNode }) => <div data-testid="bar-chart">{children}</div>,
  Bar: ({ name }: { name: string }) => <div>{name}</div>,
  CartesianGrid: () => null,
  XAxis: () => null,
  YAxis: () => null,
  Tooltip: () => null,
  Legend: () => null,
}));

const mockUseLinkedIssues = hooks.useLinkedIssues as jest.MockedFunction<typeof hooks.useLinkedIssues>;
const mockUseTeamFilter = jest.requireMock("../../../contexts/TeamFilterContext").useTeamFilter as jest.Mock;

/** The sidebar's "View as" scope: a team, or every team (a leadership or support view). */
function viewAs(team: string | null, { escalationTeam = false } = {}) {
  mockUseTeamFilter.mockReturnValue({
    effectiveTeams: team ? [team] : [],
    hasNoTeamScope: false,
    isViewingAllTeams: !team,
    isViewingAsEscalationTeam: escalationTeam,
    selectedTeam: team,
  });
}

const issues: LinkedIssue[] = [
  {
    url: "https://github.com/org/repo/issues/1",
    label: "org/repo#1",
    lastLinkedAt: "2026-01-03T09:00:00Z",
    tickets: [
      { id: "3", status: "closed", team: "team-a", linkedAt: "2026-01-01T10:00:00Z", escalatedTo: ["platform"] },
      { id: "4", status: "opened", team: "team-b", linkedAt: "2026-01-03T09:00:00Z" },
    ],
  },
  {
    url: "https://example.com/browse/KEY-2",
    label: "KEY-2",
    lastLinkedAt: "2026-01-03T12:00:00Z",
    tickets: [{ id: "4", status: "opened", team: "team-b", linkedAt: "2026-01-03T12:00:00Z" }],
  },
];

function mockIssues(data: unknown, extra: Record<string, unknown> = {}) {
  mockUseLinkedIssues.mockReturnValue({ data, isLoading: false, error: null, ...extra } as unknown as ReturnType<
    typeof hooks.useLinkedIssues
  >);
}

/** The issues the page hands to its table, by label. */
function listed() {
  return screen.getByTestId("linked-issues").textContent;
}

function tileValue(label: string) {
  return within(screen.getByText(label).parentElement as HTMLElement).getAllByText(/^\d+$/)[0].textContent;
}

describe("IssuesFromTickets", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (hooks.useTenantTeams as jest.Mock).mockReturnValue({
      data: [
        { name: "team-a", label: "Team A" },
        { name: "team-b", label: "Team B" },
      ],
    });
    (hooks.useEscalationTeams as jest.Mock).mockReturnValue({ data: [{ name: "platform", label: "Platform" }] });
    viewAs(null);
  });

  afterEach(() => clearMockUrlParamsInitial());

  it("starts on the sidebar's team, like the Tickets page", () => {
    viewAs("team-a");
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);

    expect(tileValue("Issues Linked")).toBe("1");
    expect(listed()).toBe("org/repo#1");
  });

  it("shows every team's issues when All Teams is chosen", () => {
    viewAs("team-a");
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);
    fireEvent.click(screen.getByRole("button", { name: /^Team/ }));
    fireEvent.click(screen.getByRole("option", { name: "All Teams" }));

    expect(tileValue("Issues Linked")).toBe("2");
    expect(listed()).toBe("org/repo#1, KEY-2");
  });

  it("follows a new sidebar team when no team is chosen (Home clears a chosen one)", () => {
    viewAs("team-a");
    mockIssues(issues);

    const { rerender } = render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);
    expect(listed()).toBe("org/repo#1");
    viewAs("team-b");
    rerender(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);

    expect(listed()).toBe("org/repo#1, KEY-2");
  });

  it("shows the sidebar's team in the Team filter it starts on", () => {
    viewAs("team-a");
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);

    expect(screen.getByRole("button", { name: /^Team/ })).toHaveTextContent("Team A");
  });

  it("shows every team when the team filter that started on the sidebar's team is cleared", () => {
    viewAs("team-a");
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);
    fireEvent.click(screen.getByRole("button", { name: /^Team/ }));
    fireEvent.click(screen.getByRole("option", { name: "Clear filter" }));

    expect(tileValue("Issues Linked")).toBe("2");
    expect(screen.getByRole("button", { name: /^Team/ })).toHaveTextContent("All Teams");
  });

  it("opens a shared link with its filters", () => {
    viewAs("team-a");
    setMockUrlParamsInitial({ issueTeam: "team-b", issueEscalatedTo: "", issueSearch: "#4" });
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);

    expect(listed()).toBe("org/repo#1, KEY-2");
    expect(screen.getByRole("textbox", { name: "Search issues" })).toHaveValue("#4");
    expect(screen.getByRole("button", { name: /^Team/ })).toHaveTextContent("Team B");
  });

  it("starts an escalation team on the issues escalated to it", () => {
    viewAs("platform", { escalationTeam: true });
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);

    expect(tileValue("Issues Linked")).toBe("1");
    expect(listed()).toBe("org/repo#1");

    fireEvent.click(screen.getByRole("button", { name: /^Escalated To/ }));
    fireEvent.click(screen.getByRole("option", { name: "All Teams" }));

    expect(tileValue("Issues Linked")).toBe("2");
  });

  it("shows no data, no team controls and fetches nothing for a user with no team (ADR-003)", () => {
    mockUseTeamFilter.mockReturnValue({
      effectiveTeams: ["__no_teams__"],
      hasNoTeamScope: true,
      isViewingAllTeams: false,
      isViewingAsEscalationTeam: false,
      selectedTeam: null,
    });
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);

    expect(screen.getByText("No Team Access")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /^Team/ })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /^Escalated To/ })).not.toBeInTheDocument();
    expect(screen.queryByText("Issues Linked")).not.toBeInTheDocument();
    expect(screen.queryByTestId("linked-issues")).not.toBeInTheDocument();
    expect(mockUseLinkedIssues).toHaveBeenCalledWith("2026-01-01", "2026-01-07", false);
  });

  it("offers no All Teams option when the sidebar already shows every team", () => {
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);
    fireEvent.click(screen.getByRole("button", { name: /^Team/ }));

    expect(screen.queryByRole("option", { name: "All Teams" })).not.toBeInTheDocument();
  });

  it("summarises the issues and tickets linked in the period", () => {
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);

    expect(mockUseLinkedIssues).toHaveBeenCalledWith("2026-01-01", "2026-01-07", true);
    expect(tileValue("Issues Linked")).toBe("2");
    expect(tileValue("Tickets Linked")).toBe("2");
    expect(tileValue("Issues Shared by 2+ Tickets")).toBe("1");
    expect(tileValue("Most Teams on One Issue")).toBe("2");
    expect(screen.getByText("Tickets linked")).toBeInTheDocument();
    expect(screen.getByText("New issues")).toBeInTheDocument();
    expect(listed()).toBe("org/repo#1, KEY-2");
    expect(screen.getByTestId("linked-issues")).toHaveAttribute("data-any-linked", "true");
  });

  it("narrows the page to the issues with a ticket escalated to the chosen team", () => {
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);
    fireEvent.click(screen.getByRole("button", { name: /^Escalated To/ }));
    fireEvent.click(screen.getByRole("option", { name: "Platform" }));

    expect(tileValue("Issues Linked")).toBe("1");
    // The issue is kept whole, so ticket 4 from Team B still counts towards its reach.
    expect(tileValue("Tickets Linked")).toBe("2");
    expect(tileValue("Most Teams on One Issue")).toBe("2");
    expect(listed()).toBe("org/repo#1");
  });

  it("narrows the page to the issues with a ticket raised by the chosen team", () => {
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);
    fireEvent.click(screen.getByRole("button", { name: /^Team/ }));
    fireEvent.click(screen.getByRole("option", { name: "Team A" }));

    expect(tileValue("Issues Linked")).toBe("1");
    expect(listed()).toBe("org/repo#1");
  });

  it("narrows the page to the issues a searched ticket is linked to", () => {
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);
    fireEvent.change(screen.getByRole("textbox", { name: "Search issues" }), { target: { value: "#3" } });

    expect(tileValue("Issues Linked")).toBe("1");
    expect(listed()).toBe("org/repo#1");
  });

  it("has one row of filters and no ticket-count filter", () => {
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);

    const row = screen.getByRole("textbox", { name: "Search issues" }).parentElement as HTMLElement;
    expect(within(row).getByRole("button", { name: /^Team/ })).toBeInTheDocument();
    expect(within(row).getByRole("button", { name: /^Escalated To/ })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Tickets" })).not.toBeInTheDocument();
  });

  it("offers every escalation team, even one nothing was escalated to in the period", () => {
    (hooks.useEscalationTeams as jest.Mock).mockReturnValue({
      data: [
        { name: "platform", label: "Platform" },
        { name: "network", label: "Network" },
      ],
    });
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);
    fireEvent.click(screen.getByRole("button", { name: /^Escalated To/ }));

    expect(screen.getAllByRole("option").map((o) => o.textContent)).toEqual(["Network", "Platform"]);
  });

  it("also offers a team from the data that isn't registered", () => {
    (hooks.useTenantTeams as jest.Mock).mockReturnValue({ data: [{ name: "team-a", label: "Team A" }] });
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);
    fireEvent.click(screen.getByRole("button", { name: /^Team/ }));

    expect(screen.getAllByRole("option").map((o) => o.textContent)).toEqual(["Team A", "team-b"]);
  });

  it("explains an empty result when the chosen team has no issues", () => {
    (hooks.useEscalationTeams as jest.Mock).mockReturnValue({ data: [{ name: "network", label: "Network" }] });
    mockIssues(issues);

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);
    fireEvent.click(screen.getByRole("button", { name: /^Escalated To/ }));
    fireEvent.click(screen.getByRole("option", { name: "Network" }));

    expect(tileValue("Issues Linked")).toBe("0");
  });

  it("shows an error when loading fails", () => {
    mockIssues(undefined, { error: new Error("boom") });

    render(<IssuesFromTickets dateRange={{ from: "2026-01-01", to: "2026-01-07" }} />);

    expect(screen.getByText("Error loading issues from tickets")).toBeInTheDocument();
  });
});

describe("buildTrend", () => {
  it("counts tickets and first-time issues per day, with every day of the range present", () => {
    const trend = buildTrend(issues, "2026-01-01", "2026-01-04");

    expect(trend.weekly).toBe(false);
    expect(trend.points).toEqual([
      { period: "2026-01-01", tickets: 1, newIssues: 1 },
      { period: "2026-01-02", tickets: 0, newIssues: 0 },
      // Ticket 4 was linked to both issues that day, so it counts once.
      { period: "2026-01-03", tickets: 1, newIssues: 1 },
      { period: "2026-01-04", tickets: 0, newIssues: 0 },
    ]);
  });

  it("groups ranges over a month by week, starting on Monday", () => {
    const trend = buildTrend(issues, "2025-12-01", "2026-01-31");

    expect(trend.weekly).toBe(true);
    expect(trend.points[0].period).toBe("2025-12-01");
    // 2026-01-01 and 2026-01-03 fall in the week starting Monday 2025-12-29.
    expect(trend.points.find((p) => p.period === "2025-12-29")).toEqual({ period: "2025-12-29", tickets: 2, newIssues: 2 });
  });

  it("leaves out links without a valid date instead of failing", () => {
    const undated = [{ ...issues[0], tickets: [{ id: "9", status: "opened", team: null, linkedAt: undefined as unknown as string }] }];

    expect(buildTrend(undated, "2026-01-01", "2026-01-02").points).toEqual([
      { period: "2026-01-01", tickets: 0, newIssues: 0 },
      { period: "2026-01-02", tickets: 0, newIssues: 0 },
    ]);
  });

  it("is empty when there is no range and nothing was linked", () => {
    expect(buildTrend([], undefined, undefined)).toEqual({ weekly: false, points: [] });
  });
});
