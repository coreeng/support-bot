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
};
let mockEscalationTeams: { name: string; label: string }[] | undefined;
let mockEscalationTeamsFailed = false;
let mockAckEnabled: boolean | undefined = true;
let mockAckEnabledFetching = false;
const mockUseAckEnabled = jest.fn();
const mockRefetchAckEnabled = jest.fn();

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
  useEscalationTeams: () => ({ data: mockEscalationTeams, isError: mockEscalationTeamsFailed }),
  useEscalationAckEnabled: (enabled: boolean) => {
    mockUseAckEnabled(enabled);
    return { data: mockAckEnabled, refetch: mockRefetchAckEnabled, isFetching: mockAckEnabledFetching };
  },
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
    isAckEnabled: boolean;
    isRefreshing: boolean;
    onEscalationTeamChange?: (team: string | undefined) => void;
    onRefresh: () => void;
  }) => (
    <div data-testid="escalation-section" data-team={props.escalationTeam ?? ""} data-ack={String(props.isAckEnabled)}>
      <button onClick={() => props.onEscalationTeamChange?.("team-b")}>Pick team B</button>
      <button onClick={() => props.onEscalationTeamChange?.(undefined)}>Clear team</button>
      <button onClick={props.onRefresh}>Refresh escalation</button>
      {props.isRefreshing && <span>Refreshing</span>}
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
    // Whether each escalation hook was last told to fetch (its first argument).
    const lastEnabled = () =>
      Object.fromEntries(Object.entries(mockEscalationHooks).map(([name, hook]) => [name, hook.mock.calls.at(-1)?.[0]]));
    const allHooksEnabled = (enabled: boolean) => Object.fromEntries(Object.keys(mockEscalationHooks).map((name) => [name, enabled]));

    beforeEach(() => {
      Object.values(mockEscalationHooks).forEach((hook) => {
        hook.mockClear();
        hook.refetch.mockClear();
      });
      mockSetUrlParams.mockClear();
      mockEscalationTeams = TEAMS;
      mockEscalationTeamsFailed = false;
      mockAckEnabled = true;
      mockAckEnabledFetching = false;
      mockUseAckEnabled.mockClear();
      mockRefetchAckEnabled.mockClear();
      clearMockUrlParamsInitial();
    });

    afterAll(() => {
      clearMockUrlParamsInitial();
      mockEscalationTeams = undefined;
      mockEscalationTeamsFailed = false;
      mockAckEnabled = true;
    });

    it("passes a known team from the URL to every escalation hook and the section", () => {
      setMockUrlParamsInitial({ section: "escalation", escalationTeam: "team-a" });
      render(<DashboardsPage />);

      expect(lastTeams()).toEqual(allHooksGot("team-a"));
      expect(lastEnabled()).toEqual(allHooksEnabled(true));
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

    it("waits for the team list before fetching when the URL names a team", () => {
      mockEscalationTeams = undefined;
      setMockUrlParamsInitial({ section: "escalation", escalationTeam: "team-a" });
      render(<DashboardsPage />);

      expect(lastEnabled()).toEqual(allHooksEnabled(false));
      expect(mockSetUrlParams).not.toHaveBeenCalled();
    });

    it("never fetches with an unknown team from the URL, before or after the team list arrives", async () => {
      mockEscalationTeams = undefined;
      setMockUrlParamsInitial({ section: "escalation", escalationTeam: "not-a-team" });
      const { rerender } = render(<DashboardsPage />);

      mockEscalationTeams = TEAMS;
      rerender(<DashboardsPage />);

      await waitFor(() => expect(mockSetUrlParams).toHaveBeenCalledWith({ escalationTeam: "" }));
      expect(lastEnabled()).toEqual(allHooksEnabled(true));
      expect(lastTeams()).toEqual(allHooksGot(undefined));
      for (const hook of Object.values(mockEscalationHooks)) {
        expect(hook.mock.calls.some((call) => call[0] === true && call[3] === "not-a-team")).toBe(false);
      }
    });

    it("does not refresh while waiting for the team list", () => {
      mockEscalationTeams = undefined;
      setMockUrlParamsInitial({ section: "escalation", escalationTeam: "not-a-team" });
      render(<DashboardsPage />);

      fireEvent.click(screen.getByText("Refresh escalation"));
      for (const hook of Object.values(mockEscalationHooks)) {
        expect(hook.refetch).not.toHaveBeenCalled();
      }
    });

    it("fetches straight away when no team is selected, without waiting for the team list", () => {
      mockEscalationTeams = undefined;
      setMockUrlParamsInitial({ section: "escalation" });
      render(<DashboardsPage />);

      expect(lastEnabled()).toEqual(allHooksEnabled(true));
    });

    it("sends the team as is when the team list fails to load", () => {
      mockEscalationTeams = undefined;
      mockEscalationTeamsFailed = true;
      setMockUrlParamsInitial({ section: "escalation", escalationTeam: "team-a" });
      render(<DashboardsPage />);

      expect(lastEnabled()).toEqual(allHooksEnabled(true));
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

    it.each([
      ["off", false],
      ["not known yet", undefined],
    ])("neither fetches nor shows acknowledgements while capture is %s", (_, enabled) => {
      mockAckEnabled = enabled;
      setMockUrlParamsInitial({ section: "escalation" });
      render(<DashboardsPage />);

      expect(lastEnabled()).toEqual({ ...allHooksEnabled(true), useEscalationAckPercentiles: false });
      expect(screen.getByTestId("escalation-section")).toHaveAttribute("data-ack", "false");

      fireEvent.click(screen.getByText("Refresh escalation"));
      expect(mockEscalationHooks.useEscalationAckPercentiles.refetch).not.toHaveBeenCalled();
      expect(mockEscalationHooks.useEscalationRate.refetch).toHaveBeenCalledTimes(1);
    });

    it.each([
      ["retries the capture check when it has no answer", undefined, 1],
      ["leaves the capture check alone when it said off", false, 0],
      ["leaves the capture check alone when it said on", true, 0],
    ])("on refresh, %s", (_, enabled, calls) => {
      mockAckEnabled = enabled;
      setMockUrlParamsInitial({ section: "escalation" });
      render(<DashboardsPage />);

      fireEvent.click(screen.getByText("Refresh escalation"));
      expect(mockRefetchAckEnabled).toHaveBeenCalledTimes(calls);
    });

    it.each([
      ["escalation", true],
      ["response", false],
    ])("in the %s section, asks whether capture is on: %s", (section, asked) => {
      setMockUrlParamsInitial({ section });
      render(<DashboardsPage />);

      expect(mockUseAckEnabled).toHaveBeenLastCalledWith(asked);
    });

    it("shows as refreshing while the capture check is being retried", () => {
      mockAckEnabled = undefined;
      mockAckEnabledFetching = true;
      setMockUrlParamsInitial({ section: "escalation" });
      render(<DashboardsPage />);

      expect(screen.getByText("Refreshing")).toBeInTheDocument();
    });

    it("shows acknowledgements while capture is on", () => {
      setMockUrlParamsInitial({ section: "escalation" });
      render(<DashboardsPage />);

      expect(screen.getByTestId("escalation-section")).toHaveAttribute("data-ack", "true");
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
