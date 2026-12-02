// src/components/dashboards/EscalationLifecycle.tsx
import type { LifecycleStage, LifecycleStageName } from "@/lib/types/dashboard";
import { formatDuration } from "@/lib/utils";
import { Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";

const STAGE_LABELS: Record<LifecycleStageName, string> = {
  before_escalation: "Before escalating",
  awaiting_ack: "Awaiting acknowledgement",
  ack_to_resolved: "Acknowledged to resolved",
};

interface EscalationLifecycleProps {
  data: LifecycleStage[] | undefined;
}

/** P50 and P90 per stage of a manual escalation's life, side by side so the slowest stage stands out. */
export function EscalationLifecycle({ data }: EscalationLifecycleProps) {
  const stages = Array.isArray(data) ? data : [];
  const hasData = stages.some((s) => s.escalations > 0);
  const chartData = stages.map((s) => ({
    stage: `${STAGE_LABELS[s.stage] ?? s.stage} (${s.escalations})`,
    p50: s.p50,
    p90: s.p90,
  }));

  return (
    <div className="bg-card rounded-xl border p-6">
      <h2 className="text-foreground text-base font-semibold">Escalation Lifecycle</h2>
      <p className="text-muted-foreground mb-4 text-sm">
        Where a manual escalation&apos;s time goes, for escalations opened in this range. Each stage counts only the escalations where both
        of its ends are known, shown in brackets, so the stages don&apos;t add up to a total.
      </p>
      {hasData ? (
        <ResponsiveContainer width="100%" height={240}>
          <BarChart data={chartData} layout="vertical" margin={{ left: 8, right: 16 }}>
            <CartesianGrid strokeDasharray="3 3" stroke="var(--border)" />
            <XAxis
              type="number"
              stroke="var(--border)"
              tick={{ fill: "var(--muted-foreground)", fontSize: 11 }}
              tickFormatter={(value: number) => formatDuration(value)}
            />
            <YAxis
              dataKey="stage"
              type="category"
              width={200}
              stroke="var(--border)"
              tick={{ fill: "var(--muted-foreground)", fontSize: 11 }}
            />
            <Tooltip
              formatter={(value, name) => [value == null ? "—" : formatDuration(Number(value)), name]}
              contentStyle={{
                background: "var(--popover)",
                color: "var(--popover-foreground)",
                border: "1px solid var(--border)",
                borderRadius: "8px",
                boxShadow: "0 4px 12px rgba(0,0,0,0.15)",
              }}
              labelStyle={{ color: "var(--popover-foreground)" }}
              itemStyle={{ color: "var(--popover-foreground)" }}
              cursor={{ stroke: "var(--border)", fill: "var(--accent)" }}
            />
            <Legend wrapperStyle={{ fontSize: 12, color: "var(--muted-foreground)" }} />
            <Bar dataKey="p50" name="P50" fill="var(--chart-1)" />
            <Bar dataKey="p90" name="P90" fill="var(--chart-3)" />
          </BarChart>
        </ResponsiveContainer>
      ) : (
        <p className="text-muted-foreground p-16 text-center text-sm">No manual escalations in this range</p>
      )}
    </div>
  );
}
