import type { LifecycleStage } from "@/lib/types/dashboard";
import { render, screen } from "@testing-library/react";
import { EscalationLifecycle } from "../EscalationLifecycle";

jest.mock("recharts", () => ({
  ResponsiveContainer: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
  BarChart: ({ children, data }: { children: React.ReactNode; data: { stage: string; p50: number | null }[] }) => (
    <div data-testid="bar-chart">
      {data.map((d) => (
        <span key={d.stage} data-testid="stage">
          {d.stage}:{d.p50 ?? "none"}
        </span>
      ))}
      {children}
    </div>
  ),
  Bar: ({ name, fill }: { name: string; fill: string }) => <div data-testid="bar" data-name={name} data-fill={fill} />,
  CartesianGrid: () => null,
  Legend: () => null,
  XAxis: () => null,
  YAxis: () => null,
  Tooltip: () => null,
}));

describe("EscalationLifecycle", () => {
  const stages: LifecycleStage[] = [
    { stage: "before_escalation", escalations: 3, p50: 3600, p90: 9360 },
    { stage: "awaiting_ack", escalations: 2, p50: 7200, p90: 10080 },
    { stage: "ack_to_resolved", escalations: 0, p50: null, p90: null },
  ];

  it("labels each stage with the escalations it covers, in order", () => {
    render(<EscalationLifecycle data={stages} />);

    expect(screen.getAllByTestId("stage").map((el) => el.textContent)).toEqual([
      "Before escalating (3):3600",
      "Awaiting acknowledgement (2):7200",
      "Acknowledged to resolved (0):none",
    ]);
  });

  it("draws P50 and P90 bars in chart tokens", () => {
    render(<EscalationLifecycle data={stages} />);

    const bars = screen.getAllByTestId("bar");
    expect(bars.map((b) => [b.getAttribute("data-name"), b.getAttribute("data-fill")])).toEqual([
      ["P50", "var(--chart-1)"],
      ["P90", "var(--chart-3)"],
    ]);
  });

  it("says why stages don't add up", () => {
    render(<EscalationLifecycle data={stages} />);

    expect(screen.getByText(/so the stages don.t add up to a total/)).toBeInTheDocument();
  });

  it("shows an empty state when no stage has escalations", () => {
    render(<EscalationLifecycle data={stages.map((s) => ({ ...s, escalations: 0, p50: null, p90: null }))} />);

    expect(screen.getByText("No manual escalations in this range")).toBeInTheDocument();
    expect(screen.queryByTestId("bar-chart")).not.toBeInTheDocument();
  });

  it("treats missing data as empty", () => {
    render(<EscalationLifecycle data={undefined} />);

    expect(screen.getByText("No manual escalations in this range")).toBeInTheDocument();
  });
});
