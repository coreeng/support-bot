// src/components/dashboards/__tests__/EscalationJourney.test.tsx
import { render, screen, within } from "@testing-library/react";
import { EscalationJourney } from "../EscalationJourney";

describe("EscalationJourney", () => {
  const renderJourney = (overrides: Partial<React.ComponentProps<typeof EscalationJourney>> = {}) =>
    render(
      <EscalationJourney
        tickets={10}
        escalatedTickets={4}
        escalatedWording="escalated"
        allTeams
        timeBeforeEscalation={{ escalations: 2, p50: 1800, p90: 3240 }}
        ackPercentiles={{
          acknowledged: 3,
          total: 4,
          resolvedWithoutAck: 1,
          p50: 900,
          p90: 4680,
          resolvedAfterAck: 1,
          ackToResolvedP50: 10800,
          ackToResolvedP90: 14400,
        }}
        showAcknowledgement
        {...overrides}
      />
    );

  const tile = (label: string) => screen.getByText(label).closest("div.bg-card") as HTMLElement;

  it("shows the four steps in journey order", () => {
    renderJourney();

    const labels = ["Escalation rate", "Time to escalate", "Time to acknowledge", "Acknowledged to resolved"];
    const positions = labels.map((label) => screen.getByText(label));
    for (let i = 1; i < positions.length; i++) {
      expect(positions[i - 1].compareDocumentPosition(positions[i]) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    }
  });

  it("leaves the acknowledgement steps out while acknowledgements aren't captured", () => {
    renderJourney({ showAcknowledgement: false });

    expect(screen.getByText("Escalation rate")).toBeInTheDocument();
    expect(screen.getByText("Time to escalate")).toBeInTheDocument();
    expect(screen.queryByText("Time to acknowledge")).not.toBeInTheDocument();
    expect(screen.queryByText("Acknowledged to resolved")).not.toBeInTheDocument();
  });

  it("shows the escalation rate with its counts", () => {
    renderJourney();

    expect(within(tile("Escalation rate")).getByText("40.0%")).toBeInTheDocument();
    expect(
      within(tile("Escalation rate")).getByText("4 of 10 tickets opened in this range were escalated, manually or automatically")
    ).toBeInTheDocument();
  });

  it("names the chosen team and drops the manual-or-automatic note", () => {
    renderJourney({ escalatedWording: "escalated to Team A", allTeams: false });

    expect(within(tile("Escalation rate")).getByText("4 of 10 tickets opened in this range were escalated to Team A")).toBeInTheDocument();
  });

  it("shows each duration as P50, with P90 underneath", () => {
    renderJourney();

    expect(within(tile("Time to escalate")).getByText("30m")).toBeInTheDocument();
    expect(within(tile("Time to escalate")).getByText("P90 54m")).toBeInTheDocument();
    expect(within(tile("Time to acknowledge")).getByText("15m")).toBeInTheDocument();
    expect(within(tile("Time to acknowledge")).getByText("P90 1.3h")).toBeInTheDocument();
    expect(within(tile("Acknowledged to resolved")).getByText("3.0h")).toBeInTheDocument();
    expect(within(tile("Acknowledged to resolved")).getByText("P90 4.0h")).toBeInTheDocument();
    // Each big duration is labelled P50; the rate tile is a share, so it has no caption.
    for (const label of ["Time to escalate", "Time to acknowledge", "Acknowledged to resolved"]) {
      expect(within(tile(label)).getByText("P50")).toBeInTheDocument();
    }
    expect(within(tile("Escalation rate")).queryByText("P50")).not.toBeInTheDocument();
  });

  it("says how many escalations were acknowledged and resolved", () => {
    renderJourney();

    expect(within(tile("Time to acknowledge")).getByText(/3 of 4 were acknowledged, 1 resolved without an ack/)).toBeInTheDocument();
    expect(
      within(tile("Acknowledged to resolved")).getByText(/Based on 1 escalation that was acknowledged and resolved$/)
    ).toBeInTheDocument();
  });

  it("shows dashes, and no 90% line, when nothing was measured", () => {
    renderJourney({
      tickets: 0,
      escalatedTickets: 0,
      timeBeforeEscalation: { escalations: 0, p50: 0, p90: 0 },
      ackPercentiles: {
        acknowledged: 0,
        total: 1,
        resolvedWithoutAck: 0,
        p50: 0,
        p90: 0,
        resolvedAfterAck: 0,
        ackToResolvedP50: 0,
        ackToResolvedP90: 0,
      },
    });

    for (const label of ["Escalation rate", "Time to escalate", "Time to acknowledge", "Acknowledged to resolved"]) {
      expect(within(tile(label)).getByText("—")).toBeInTheDocument();
    }
    expect(screen.queryByText(/P90/)).not.toBeInTheDocument();
    expect(screen.queryByText("P50")).not.toBeInTheDocument();
    expect(within(tile("Time to acknowledge")).getByText(/0 of 1 was acknowledged, 0 resolved without an ack/)).toBeInTheDocument();
  });

  it("handles missing data", () => {
    renderJourney({ timeBeforeEscalation: undefined, ackPercentiles: undefined });

    expect(within(tile("Time to escalate")).getByText("—")).toBeInTheDocument();
    expect(within(tile("Time to acknowledge")).getByText("—")).toBeInTheDocument();
    expect(within(tile("Acknowledged to resolved")).getByText("—")).toBeInTheDocument();
  });

  it("leaves the escalation rate counts out until they have loaded", () => {
    renderJourney({ tickets: undefined, escalatedTickets: undefined });

    expect(within(tile("Escalation rate")).getByText("—")).toBeInTheDocument();
    expect(
      within(tile("Escalation rate")).getByText("Tickets opened in this range that were escalated, manually or automatically")
    ).toBeInTheDocument();
  });

  it("leaves the acknowledgement counts out until they have loaded", () => {
    renderJourney({ ackPercentiles: undefined });

    expect(
      within(tile("Time to acknowledge")).getByText("From a manual escalation to the escalated team's first reply or reaction")
    ).toBeInTheDocument();
    expect(
      within(tile("Acknowledged to resolved")).getByText("From the team's first response to the escalation resolving")
    ).toBeInTheDocument();
    expect(screen.queryByText(/were acknowledged|was acknowledged|Based on/)).not.toBeInTheDocument();
  });
});
