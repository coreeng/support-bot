// src/components/dashboards/__tests__/EscalationSLASection.test.tsx
import type { EscalationRate, EscalationTeamScorecardRow, EscalationTopic, ResolutionByEscalation } from "@/lib/types/dashboard";
import { fireEvent, render, screen, within } from "@testing-library/react";
import { EscalationSLASection } from "../EscalationSLASection";

jest.mock("../../../lib/hooks", () => ({
  useEscalationTeams: () => ({ data: [{ name: "team-a", label: "Team A", types: ["escalation"] }] }),
  useTenantTeams: () => ({ data: [{ name: "tenant-a", label: "Tenant Team A" }] }),
  useRegistry: () => ({ data: { impacts: [], tags: [{ code: "tag-net", label: "Networking" }] } }),
}));

jest.mock("../TimeSeriesChart", () => ({
  TimeSeriesChart: ({ title, data }: { title: string; data: { rate: number | null }[] }) => (
    <div data-testid="time-series-chart">
      <h3>{title}</h3>
      <div>Rates: {data.map((d) => d.rate ?? "gap").join(",")}</div>
    </div>
  ),
}));

jest.mock("../../ui/single-select-filter", () => ({
  SingleSelectFilter: ({
    title,
    value,
    onChange,
    options,
  }: {
    title: string;
    value?: string;
    onChange: (value: string | undefined) => void;
    options: { value: string; label: string }[];
  }) => (
    <div data-testid="team-filter" data-value={value ?? ""}>
      {title}
      {options.map((o) => (
        <button key={o.value} onClick={() => onChange(o.value)}>
          pick {o.label}
        </button>
      ))}
    </div>
  ),
}));

jest.mock("../RefreshButton", () => ({
  RefreshButton: ({ onRefresh, isRefreshing }: { onRefresh: () => void; isRefreshing: boolean }) => (
    <button data-testid="refresh-button" onClick={onRefresh} disabled={isRefreshing}>
      {isRefreshing ? "Refreshing..." : "Refresh"}
    </button>
  ),
}));

describe("EscalationSLASection", () => {
  const escalationRate: EscalationRate = {
    granularity: "DAY",
    data: [
      { date: "2024-01-01", tickets: 4, escalatedTickets: 1, rate: 0.25 },
      { date: "2024-01-02", tickets: 6, escalatedTickets: 3, rate: 0.5 },
      { date: "2024-01-03", tickets: 0, escalatedTickets: 0, rate: 0 },
    ],
  };

  const resolutionEscalatedVsNot: ResolutionByEscalation[] = [
    { escalated: true, tickets: 4, p50: 7200, p90: 14400 },
    { escalated: false, tickets: 6, p50: 3600, p90: 5400 },
  ];

  const scorecard: EscalationTeamScorecardRow[] = [
    {
      team: "team-a",
      escalations: 3,
      open: 1,
      resolutionP50: 5400,
      resolutionP90: 9000,
      ackP50: 1200,
      ackP90: 2700,
      acknowledgedPct: 0.5,
    },
    {
      team: "team-b",
      escalations: 1,
      open: 1,
      resolutionP50: null,
      resolutionP90: null,
      ackP50: null,
      ackP90: null,
      acknowledgedPct: null,
    },
  ];

  const topics: EscalationTopic[] = [
    { tag: "tag-net", escalations: 2, avgSeconds: 18000, totalSeconds: 36000, avgWaitSeconds: 7200 },
    { tag: "tag-access", escalations: 3, avgSeconds: 3600, totalSeconds: 10800, avgWaitSeconds: null },
  ];

  const renderSection = (overrides: Partial<React.ComponentProps<typeof EscalationSLASection>> = {}) =>
    render(
      <EscalationSLASection
        escalationRate={escalationRate}
        resolutionEscalatedVsNot={resolutionEscalatedVsNot}
        escalationTeamScorecard={scorecard}
        escalationTopics={topics}
        timeBeforeEscalation={{ escalations: 2, p50: 1800, p90: 3240 }}
        escalationRateByTeam={[{ team: "tenant-a", tickets: 8, escalatedTickets: 2, rate: 0.25 }]}
        escalationAckPercentiles={{
          acknowledged: 3,
          total: 4,
          resolvedWithoutAck: 1,
          p50: 900,
          p90: 4680,
          resolvedAfterAck: 1,
          ackToResolvedP50: 10800,
          ackToResolvedP90: 10800,
        }}
        isAckEnabled
        isRefreshing={false}
        onRefresh={jest.fn()}
        {...overrides}
      />
    );

  it("renders the header and wires the refresh button", () => {
    const onRefresh = jest.fn();
    renderSection({ onRefresh });

    expect(screen.getByText("Escalation Analysis")).toBeInTheDocument();
    fireEvent.click(screen.getByTestId("refresh-button"));
    expect(onRefresh).toHaveBeenCalledTimes(1);
  });

  it("shows the overall escalation rate from the summed cohort", () => {
    renderSection();

    expect(screen.getByText("40.0%")).toBeInTheDocument();
    expect(screen.getByText("4 of 10 tickets opened in this range were escalated, manually or automatically")).toBeInTheDocument();
  });

  it("plots the rate as a percentage per bucket", () => {
    renderSection();

    expect(screen.getByText("Escalation Rate Over Time (daily)")).toBeInTheDocument();
    expect(screen.getByText("Rates: 25,50,gap")).toBeInTheDocument();
  });

  it("shows the escalated vs not-escalated resolution comparison", () => {
    renderSection();

    expect(screen.getByText("Resolution: Escalated vs Not Escalated")).toBeInTheDocument();
    expect(screen.getByTitle("Escalated, P50: 2.0h")).toBeInTheDocument();
  });

  it("uses singular wording for a single ticket", () => {
    renderSection({
      escalationRate: { granularity: "DAY", data: [{ date: "2024-01-01", tickets: 1, escalatedTickets: 1, rate: 1 }] },
      resolutionEscalatedVsNot: [{ escalated: true, tickets: 1, p50: 60, p90: 60 }],
    });

    expect(screen.getByText("(1 ticket)")).toBeInTheDocument();
    expect(screen.getByText("1 of 1 ticket opened in this range was escalated, manually or automatically")).toBeInTheDocument();
  });

  it("renders escalations by receiving team with labels and a dash for unresolved teams", () => {
    renderSection();

    expect(screen.getByText("Escalations by Receiving Team")).toBeInTheDocument();

    const teamARow = screen.getByText("Team A").closest("tr") as HTMLElement;
    expect(within(teamARow).getByText(/1\.5h/)).toBeInTheDocument();
    expect(within(teamARow).getByText(/2\.5h/)).toBeInTheDocument();

    const teamBRow = screen.getByText("team-b").closest("tr") as HTMLElement;
    expect(within(teamBRow).getAllByText("—")).toHaveLength(3);
  });

  it("shows the acknowledged share and ack time per receiving team", () => {
    renderSection();

    const teamARow = screen.getByText("Team A").closest("tr") as HTMLElement;
    expect(within(teamARow).getByText("50.0%")).toBeInTheDocument();
    expect(within(teamARow).getByText(/20m/)).toBeInTheDocument();
    expect(within(teamARow).getByText(/45m/)).toBeInTheDocument();
    expect(screen.getByText(/Acknowledgement covers manual escalations only/)).toBeInTheDocument();
  });

  it("hides every acknowledgement figure while acknowledgements aren't captured", () => {
    renderSection({ isAckEnabled: false, escalationAckPercentiles: undefined, escalationTeam: "team-a" });

    expect(screen.queryByText("Time to acknowledge")).not.toBeInTheDocument();
    expect(screen.queryByText("Acknowledged to resolved")).not.toBeInTheDocument();
    expect(screen.queryByText("Acknowledged")).not.toBeInTheDocument();
    expect(screen.queryByText(/Acknowledgement covers/)).not.toBeInTheDocument();
    expect(screen.queryByText(/how quickly it responds/)).not.toBeInTheDocument();
    const teamARow = screen
      .getAllByText("Team A")
      .map((el) => el.closest("tr"))
      .find(Boolean) as HTMLElement;
    expect(within(teamARow).queryByText("50.0%")).not.toBeInTheDocument();
    expect(within(teamARow).getAllByRole("cell")).toHaveLength(4);
  });

  it("spans the empty table across the columns shown", () => {
    renderSection({ isAckEnabled: false, escalationTeamScorecard: [] });

    expect(screen.getByText("No escalations in this range")).toHaveAttribute("colspan", "4");
  });

  it("leads with the escalation journey, from the rate to acknowledged-to-resolved", () => {
    renderSection();

    const tile = (label: string) => screen.getByText(label, { selector: "p" }).closest("div.bg-card") as HTMLElement;
    expect(within(tile("Escalation rate")).getByText("40.0%")).toBeInTheDocument();
    expect(within(tile("Time to escalate")).getByText("30m")).toBeInTheDocument();
    expect(within(tile("Time to escalate")).getByText("P90 54m")).toBeInTheDocument();
    expect(within(tile("Time to acknowledge")).getByText("15m")).toBeInTheDocument();
    expect(within(tile("Time to acknowledge")).getByText("P90 1.3h")).toBeInTheDocument();
    expect(within(tile("Acknowledged to resolved")).getByText("3.0h")).toBeInTheDocument();
  });

  it("ranks topics in the order the API returns them, labelled from the registry", () => {
    renderSection();

    const firstRow = screen.getByText("Networking").closest("tr") as HTMLElement;
    expect(within(firstRow).getByText("1")).toBeInTheDocument();
    expect(within(firstRow).getByText("10.0h")).toBeInTheDocument();
    expect(within(firstRow).getByText("2.0h")).toBeInTheDocument();
    // A code missing from the registry is shown as is.
    const secondRow = screen.getByText("tag-access").closest("tr") as HTMLElement;
    expect(within(secondRow).getByText("2")).toBeInTheDocument();
    expect(within(secondRow).getByText("—")).toBeInTheDocument();
    expect(screen.getByText(/average time from a ticket opening to each manual escalation with the tag/)).toBeInTheDocument();
  });

  it("handles missing data without crashing", () => {
    renderSection({
      escalationRate: undefined,
      resolutionEscalatedVsNot: undefined,
      escalationTeamScorecard: undefined,
      escalationTopics: undefined,
      timeBeforeEscalation: undefined,
      escalationRateByTeam: undefined,
      escalationAckPercentiles: undefined,
    });

    expect(screen.getByText("No escalations in this range")).toBeInTheDocument();
    expect(screen.getByText("No closed tickets in this range")).toBeInTheDocument();
    expect(screen.getByText("No resolved, tagged escalations in this range")).toBeInTheDocument();
    expect(screen.getAllByText("—").length).toBeGreaterThanOrEqual(2);
    expect(screen.getByText("No escalated tickets in this range")).toBeInTheDocument();
    // Without the rate there are no counts to give, so the tile says what it measures rather than "0 of 0".
    expect(screen.getByText("Tickets opened in this range that were escalated, manually or automatically")).toBeInTheDocument();
    expect(screen.queryByText(/0 of 0/)).not.toBeInTheDocument();
  });

  it("gives the counts when the rate loaded with no tickets", () => {
    renderSection({ escalationRate: { granularity: "DAY", data: [] } });

    expect(screen.getByText("0 of 0 tickets opened in this range were escalated, manually or automatically")).toBeInTheDocument();
  });

  it("shows the rate by requesting team", () => {
    renderSection();

    const tenantRow = screen.getByText("Tenant Team A").closest("tr") as HTMLElement;
    expect(within(tenantRow).getByText("25.0%")).toBeInTheDocument();
  });

  it("offers the escalation teams as a filter and reports the choice", () => {
    const onEscalationTeamChange = jest.fn();
    renderSection({ onEscalationTeamChange });

    expect(screen.getByTestId("team-filter")).toHaveTextContent("Escalated to");
    fireEvent.click(screen.getByText("pick Team A"));
    expect(onEscalationTeamChange).toHaveBeenCalledWith("team-a");
  });

  it("keeps a selected team that is not in the list, so it can be cleared", () => {
    renderSection({ escalationTeam: "not-listed", onEscalationTeamChange: jest.fn() });

    expect(screen.getByTestId("team-filter")).toHaveAttribute("data-value", "not-listed");
    expect(screen.getByText("pick not-listed")).toBeInTheDocument();
    expect(screen.getByText("pick Team A")).toBeInTheDocument();
  });

  it("hides the filter when the page doesn't wire it", () => {
    renderSection();

    expect(screen.queryByTestId("team-filter")).not.toBeInTheDocument();
  });

  it("names the chosen team in the wording", () => {
    renderSection({ escalationTeam: "team-a", onEscalationTeamChange: jest.fn() });

    expect(screen.getByTestId("team-filter")).toHaveAttribute("data-value", "team-a");
    expect(screen.getByText("How often tickets go to Team A, how quickly it responds, and where the time goes")).toBeInTheDocument();
    expect(screen.getByText("4 of 10 tickets opened in this range were escalated to Team A")).toBeInTheDocument();
  });

  it("treats a non-object rate payload as empty", () => {
    renderSection({ escalationRate: [] as unknown as EscalationRate });

    expect(screen.getByText("Rates:")).toBeInTheDocument();
  });
});
