import { clearMockUrlParamsInitial, useMockUrlParams as mockUseUrlParams, setMockUrlParamsInitial } from "@/test-utils/mock-url-params";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import DashboardsPage from "../dashboards";

jest.mock("../../../hooks/useAuth", () => ({
  useAuth: () => ({
    user: {
      email: "test@example.com",
      teams: [{ name: "Tenant A", types: ["tenant"], groupRefs: [] }],
    },
    isLoading: false,
    isAuthenticated: true,
  }),
}));

jest.mock("../../../contexts/TeamFilterContext", () => ({
  useTeamFilter: () => ({
    hasUnrestrictedDataScope: true,
  }),
}));

// Mock hooks to avoid real data fetching / QueryClient
// Mock useUrlParams with a useState-based implementation so section and filter
// changes re-render the component correctly.
// The setter is wrapped in a spy so tests can see what the page writes back to the URL.
const mockSetUrlParams = jest.fn();
jest.mock("../../../lib/hooks/useUrlParams", () => ({
  ...jest.requireActual("../../../lib/hooks/useUrlParams"),
  useUrlParams: (defaults: Record<string, string>) => {
    const [params, setParams] = mockUseUrlParams(defaults);
    return [
      params,
      (updates: Record<string, string>) => {
        mockSetUrlParams(updates);
        setParams(updates);
      },
    ];
  },
}));

// The escalation hooks record their arguments so the tests can check which team each one asked for.
// Each hook has its own refetch, so the refresh test can tell them apart.
const mockEscalationHook = (data: unknown) => {
  const refetch = jest.fn();
  return Object.assign(
    jest.fn((..._args: unknown[]) => ({ data, refetch, isFetching: false })),
    { refetch }
  );
};
const mockEscalationHooks = {
  useEscalationRate: mockEscalationHook({ granularity: "DAY", data: [] }),
  useResolutionEscalatedVsNot: mockEscalationHook([]),
  useEscalationTeamScorecard: mockEscalationHook([]),
  useEscalationTopics: mockEscalationHook([]),
  useTimeBeforeEscalation: mockEscalationHook(undefined),
  useEscalationRateByTeam: mockEscalationHook([]),
  useEscalationAckPercentiles: mockEscalationHook(undefined),
  useEscalationLifecycle: mockEscalationHook(undefined),
};
let mockEscalationTeams: { name: string; label: string }[] | undefined;

jest.mock("../../../lib/hooks", () => ({
  useFirstResponsePercentiles: () => ({ data: { p50: 1, p90: 2 } }),
  useTicketResolutionPercentiles: () => ({ data: { p50: 1, p75: 2, p90: 3 } }),
  useFirstResponseDurationDistribution: () => ({ data: [] }),
  useUnattendedQueriesCount: () => ({ data: { count: 0 } }),
  useTicketResolutionDurationDistribution: () => ({ data: [] }),
  useResolutionTimesByWeek: () => ({ data: [] }),
  useUnresolvedTicketAges: () => ({ data: { p50: "1 day", p90: "2 days" } }),
  useIncomingVsResolvedRate: () => ({ data: { granularity: "DAY", data: [] } }),
  // Delegates, because jest.mock factories run before this file's own declarations.
  useEscalationRate: (...args: unknown[]) => mockEscalationHooks.useEscalationRate(...args),
  useResolutionEscalatedVsNot: (...args: unknown[]) => mockEscalationHooks.useResolutionEscalatedVsNot(...args),
  useEscalationTeamScorecard: (...args: unknown[]) => mockEscalationHooks.useEscalationTeamScorecard(...args),
  useEscalationTopics: (...args: unknown[]) => mockEscalationHooks.useEscalationTopics(...args),
  useTimeBeforeEscalation: (...args: unknown[]) => mockEscalationHooks.useTimeBeforeEscalation(...args),
  useEscalationRateByTeam: (...args: unknown[]) => mockEscalationHooks.useEscalationRateByTeam(...args),
  useEscalationAckPercentiles: (...args: unknown[]) => mockEscalationHooks.useEscalationAckPercentiles(...args),
  useEscalationLifecycle: (...args: unknown[]) => mockEscalationHooks.useEscalationLifecycle(...args),
  useEscalationTeams: () => ({ data: mockEscalationTeams }),
  useWeeklyTicketCounts: () => ({ data: [] }),
  useWeeklyComparison: () => ({ data: [] }),
  useTopEscalatedTagsThisWeek: () => ({ data: [] }),
  useResolutionTimeByTag: () => ({ data: [] }),
}));

jest.mock("../ResponseSLASection", () => ({
  ResponseSLASection: () => <div data-testid="response-section">Response Section</div>,
}));
jest.mock("../ResolutionSLASection", () => ({
  ResolutionSLASection: () => <div data-testid="resolution-section">Resolution Section</div>,
}));
jest.mock("../EscalationSLASection", () => ({
  EscalationSLASection: (props: {
    escalationTeam?: string;
    onEscalationTeamChange?: (team: string | undefined) => void;
    onRefresh: () => void;
  }) => (
    <div data-testid="escalation-section" data-team={props.escalationTeam ?? ""}>
      <button onClick={() => props.onEscalationTeamChange?.("team-b")}>Pick team B</button>
      <button onClick={() => props.onEscalationTeamChange?.(undefined)}>Clear team</button>
      <button onClick={props.onRefresh}>Refresh escalation</button>
    </div>
  ),
}));
jest.mock("../WeeklyTrendsSection", () => ({
  WeeklyTrendsSection: () => <div data-testid="weekly-section">Weekly Section</div>,
}));

describe("Dashboards shell", () => {
  it("renders header and quick filters", () => {
    render(<DashboardsPage />);

    expect(screen.getByText("SLA Dashboards")).toBeInTheDocument();
    // Date filter trigger is rendered as a Radix Select combobox.
    expect(screen.getByTestId("sla-date-filter")).toBeInTheDocument();
  });

  it("updates date range when quick filters are changed", () => {
    render(<DashboardsPage />);

    const dateSelect = screen.getByTestId("sla-date-filter") as HTMLSelectElement;

    fireEvent.change(dateSelect, { target: { value: "lastWeek" } });
    expect(dateSelect.value).toBe("lastWeek");

    fireEvent.change(dateSelect, { target: { value: "lastMonth" } });
    expect(dateSelect.value).toBe("lastMonth");
  });

  describe("escalation team filter", () => {
    const TEAMS = [
      { name: "team-a", label: "Team A" },
      { name: "team-b", label: "Team B" },
    ];

    // The team each escalation hook was last called with (its fourth argument).
    const lastTeams = () =>
      Object.fromEntries(Object.entries(mockEscalationHooks).map(([name, hook]) => [name, hook.mock.calls.at(-1)?.[3]]));
    const allHooksGot = (team: string | undefined) => Object.fromEntries(Object.keys(mockEscalationHooks).map((name) => [name, team]));

    beforeEach(() => {
      Object.values(mockEscalationHooks).forEach((hook) => {
        hook.mockClear();
        hook.refetch.mockClear();
      });
      mockSetUrlParams.mockClear();
      mockEscalationTeams = TEAMS;
      clearMockUrlParamsInitial();
    });

    afterAll(() => {
      clearMockUrlParamsInitial();
      mockEscalationTeams = undefined;
    });

    it("passes a known team from the URL to every escalation hook and the section", () => {
      setMockUrlParamsInitial({ section: "escalation", escalationTeam: "team-a" });
      render(<DashboardsPage />);

      expect(lastTeams()).toEqual(allHooksGot("team-a"));
      expect(screen.getByTestId("escalation-section")).toHaveAttribute("data-team", "team-a");
    });

    it("asks every escalation hook for all teams when none is selected", () => {
      setMockUrlParamsInitial({ section: "escalation" });
      render(<DashboardsPage />);

      expect(lastTeams()).toEqual(allHooksGot(undefined));
    });

    it("drops a team code that is not a configured escalation team", async () => {
      setMockUrlParamsInitial({ section: "escalation", escalationTeam: "not-a-team" });
      render(<DashboardsPage />);

      await waitFor(() => expect(mockSetUrlParams).toHaveBeenCalledWith({ escalationTeam: "" }));
      expect(screen.getByTestId("escalation-section")).toHaveAttribute("data-team", "");
      expect(lastTeams()).toEqual(allHooksGot(undefined));
      for (const hook of Object.values(mockEscalationHooks)) {
        expect(hook.mock.calls.some((call) => call[3] === "not-a-team")).toBe(false);
      }
    });

    it("keeps the team from the URL while the team list is still loading", () => {
      mockEscalationTeams = undefined;
      setMockUrlParamsInitial({ section: "escalation", escalationTeam: "team-a" });
      render(<DashboardsPage />);

      expect(lastTeams()).toEqual(allHooksGot("team-a"));
      expect(mockSetUrlParams).not.toHaveBeenCalled();
    });

    it("updates every escalation hook when the section picks or clears a team", () => {
      setMockUrlParamsInitial({ section: "escalation" });
      render(<DashboardsPage />);

      fireEvent.click(screen.getByText("Pick team B"));
      expect(lastTeams()).toEqual(allHooksGot("team-b"));

      fireEvent.click(screen.getByText("Clear team"));
      expect(lastTeams()).toEqual(allHooksGot(undefined));
    });

    it("refetches every escalation panel on refresh", () => {
      setMockUrlParamsInitial({ section: "escalation" });
      render(<DashboardsPage />);

      fireEvent.click(screen.getByText("Refresh escalation"));
      for (const [name, hook] of Object.entries(mockEscalationHooks)) {
        expect({ name, calls: hook.refetch.mock.calls.length }).toEqual({ name, calls: 1 });
      }
    });
  });
});
