// src/components/dashboards/EscalationSLASection.tsx
import { SingleSelectFilter } from "@/components/ui/single-select-filter";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { useEscalationTeams, useRegistry } from "@/lib/hooks";
import type {
  EscalationAckPercentiles,
  EscalationRate,
  EscalationTeamScorecardRow,
  EscalationTopic,
  LifecycleStage,
  ResolutionByEscalation,
  TeamEscalationRate,
  TimeBeforeEscalation,
} from "@/lib/types/dashboard";
import { formatDuration, formatOptionalDuration, formatPercent, formatTicketCount } from "@/lib/utils";
import { EscalationLifecycle } from "./EscalationLifecycle";
import { EscalationRateByTeam } from "./EscalationRateByTeam";
import { MetricCard } from "./MetricCard";
import { PercentileCard } from "./PercentileCard";
import { RefreshButton } from "./RefreshButton";
import { ResolutionComparison } from "./ResolutionComparison";
import { TimeSeriesChart } from "./TimeSeriesChart";

interface EscalationSLASectionProps {
  escalationRate: EscalationRate | undefined;
  resolutionEscalatedVsNot: ResolutionByEscalation[] | undefined;
  escalationTeamScorecard: EscalationTeamScorecardRow[] | undefined;
  escalationTopics: EscalationTopic[] | undefined;
  timeBeforeEscalation: TimeBeforeEscalation | undefined;
  escalationRateByTeam: TeamEscalationRate[] | undefined;
  escalationAckPercentiles: EscalationAckPercentiles | undefined;
  escalationLifecycle: LifecycleStage[] | undefined;
  /** The receiving team every panel is narrowed to; undefined for all teams. */
  escalationTeam?: string;
  onEscalationTeamChange?: (team: string | undefined) => void;
  isRefreshing: boolean;
  onRefresh: () => void;
}

export function EscalationSLASection({
  escalationRate,
  resolutionEscalatedVsNot,
  escalationTeamScorecard,
  escalationTopics,
  timeBeforeEscalation,
  escalationRateByTeam,
  escalationAckPercentiles,
  escalationLifecycle,
  escalationTeam,
  onEscalationTeamChange,
  isRefreshing,
  onRefresh,
}: EscalationSLASectionProps) {
  const { data: escalationTeams } = useEscalationTeams();
  const { data: registry } = useRegistry();

  const escalationCount = timeBeforeEscalation?.escalations ?? 0;
  const waitValue = (seconds: number | undefined) => (escalationCount > 0 && seconds != null ? formatDuration(seconds) : "—");

  const acknowledgedCount = escalationAckPercentiles?.acknowledged ?? 0;
  const manualCount = escalationAckPercentiles?.total ?? 0;
  const resolvedWithoutAckCount = escalationAckPercentiles?.resolvedWithoutAck ?? 0;
  const ackValue = (seconds: number | undefined) => (acknowledgedCount > 0 && seconds != null ? formatDuration(seconds) : "—");

  const teamLabel = (code: string) => escalationTeams?.find((t) => t.name === code)?.label || code;
  const knownTeamOptions = (escalationTeams ?? []).map((t) => ({ value: t.name, label: t.label || t.name }));
  // A selected team missing from the list (still loading, or the list failed to load) stays visible, so it can be cleared.
  const teamOptions =
    escalationTeam && !knownTeamOptions.some((o) => o.value === escalationTeam)
      ? [...knownTeamOptions, { value: escalationTeam, label: escalationTeam }]
      : knownTeamOptions;
  // "escalated" or "escalated to <team>", for the panels' wording.
  const escalatedWording = escalationTeam ? `escalated to ${teamLabel(escalationTeam)}` : "escalated";
  const tagLabel = (code: string) => registry?.tags.find((t) => t.code === code)?.label || code;

  // Tolerate a non-object payload (e.g. an empty-array mock) as "no data".
  const ratePoints = Array.isArray(escalationRate?.data) ? escalationRate.data : [];
  const totalTickets = ratePoints.reduce((sum, p) => sum + p.tickets, 0);
  const totalEscalated = ratePoints.reduce((sum, p) => sum + p.escalatedTickets, 0);
  const rateChartData = ratePoints.map((p) => ({
    week: p.date,
    // A bucket with no tickets has no rate: null leaves a gap in the line instead of a drop to 0%.
    rate: p.tickets > 0 ? Math.round(p.rate * 1000) / 10 : null,
    tickets: p.tickets,
    escalatedTickets: p.escalatedTickets,
  }));

  return (
    <div>
      <div className="mb-6 flex items-center justify-between">
        <div>
          <h2 className="text-foreground text-base font-semibold">Escalation Analysis</h2>
          <p className="text-muted-foreground text-sm">
            {escalationTeam
              ? `How often tickets go to ${teamLabel(escalationTeam)}, how quickly it responds, and where the time goes`
              : "How often tickets escalate, how long escalations take, and where the time goes"}
          </p>
        </div>
        <div className="flex items-center gap-2">
          {onEscalationTeamChange && (
            <SingleSelectFilter title="Escalated to" value={escalationTeam} onChange={onEscalationTeamChange} options={teamOptions} />
          )}
          <RefreshButton onRefresh={onRefresh} isRefreshing={isRefreshing} />
        </div>
      </div>

      <div className="mb-6 grid grid-cols-1 gap-6 lg:grid-cols-3">
        <div className="lg:col-span-2">
          <ResolutionComparison data={resolutionEscalatedVsNot} />
        </div>
        <div className="flex flex-col gap-6">
          <MetricCard
            title="Escalation Rate"
            value={totalTickets > 0 ? formatPercent(totalEscalated / totalTickets) : "—"}
            description={`${totalEscalated} of ${formatTicketCount(totalTickets)} opened in this range ${totalEscalated === 1 ? "was" : "were"} ${escalatedWording}${escalationTeam ? "" : ", manually or automatically"}`}
            colorScheme="orange"
          />
          <PercentileCard
            title="Time Before Escalating"
            description="From a ticket opening to its first manual escalation"
            p50={waitValue(timeBeforeEscalation?.p50)}
            p90={waitValue(timeBeforeEscalation?.p90)}
          />
        </div>
      </div>

      <div className="mb-6 grid grid-cols-1 gap-6 lg:grid-cols-3">
        <div className="lg:col-span-2">
          <EscalationLifecycle data={escalationLifecycle} />
        </div>
        <div className="flex flex-col gap-6">
          <PercentileCard
            title="Time to Acknowledge"
            description="From a manual escalation to the escalated team's first reply or reaction"
            p50={ackValue(escalationAckPercentiles?.p50)}
            p90={ackValue(escalationAckPercentiles?.p90)}
          />
          <MetricCard
            title="Acknowledged"
            value={manualCount > 0 ? formatPercent(acknowledgedCount / manualCount) : "—"}
            description={`${acknowledgedCount} of ${manualCount} manual ${manualCount === 1 ? "escalation" : "escalations"} opened in this range ${acknowledgedCount === 1 ? "was" : "were"} acknowledged by the escalated team, ${resolvedWithoutAckCount} resolved without an ack`}
            colorScheme="blue"
          />
        </div>
      </div>

      <div className="mb-6">
        <TimeSeriesChart
          title={`Escalation Rate Over Time (${escalationRate?.granularity === "WEEK" ? "weekly" : "daily"})`}
          data={rateChartData}
          lines={[{ dataKey: "rate", name: "Escalation rate", color: "var(--chart-7)" }]}
          yAxisLabel="% of tickets"
          tooltipFormatter={(value, name, item) => [
            value == null
              ? "No tickets"
              : `${formatPercent(Number(value) / 100)} (${item.payload?.escalatedTickets ?? 0} of ${item.payload?.tickets ?? 0})`,
            name,
          ]}
        />
      </div>

      <div className="mb-6 grid grid-cols-1 gap-6 xl:grid-cols-2">
        <EscalationRateByTeam data={escalationRateByTeam} />

        <div className="bg-card rounded-xl border p-6">
          <h2 className="text-foreground text-base font-semibold">Escalations by Receiving Team</h2>
          <p className="text-muted-foreground mb-4 text-sm">
            Escalations opened in this range, by the team they were escalated to. The ack columns cover manual escalations only.
          </p>
          <div className="overflow-hidden rounded-lg border">
            <Table>
              <TableHeader className="bg-muted">
                <TableRow>
                  <TableHead>Team</TableHead>
                  <TableHead className="text-right">Escalations</TableHead>
                  <TableHead className="text-right">Open</TableHead>
                  <TableHead className="text-right">Resolution P50</TableHead>
                  <TableHead className="text-right">Resolution P90</TableHead>
                  <TableHead className="text-right">Ack P50</TableHead>
                  <TableHead className="text-right">Ack P90</TableHead>
                  <TableHead className="text-right">Acknowledged</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {escalationTeamScorecard && escalationTeamScorecard.length > 0 ? (
                  escalationTeamScorecard.map((row) => (
                    <TableRow key={row.team}>
                      <TableCell className="text-foreground">{teamLabel(row.team)}</TableCell>
                      <TableCell className="text-right font-mono text-sm tabular-nums">{row.escalations}</TableCell>
                      <TableCell className="text-right font-mono text-sm tabular-nums">{row.open}</TableCell>
                      <TableCell className="text-right font-mono text-sm tabular-nums">
                        {formatOptionalDuration(row.resolutionP50)}
                      </TableCell>
                      <TableCell className="text-right font-mono text-sm tabular-nums">
                        {formatOptionalDuration(row.resolutionP90)}
                      </TableCell>
                      <TableCell className="text-right font-mono text-sm tabular-nums">{formatOptionalDuration(row.ackP50)}</TableCell>
                      <TableCell className="text-right font-mono text-sm tabular-nums">{formatOptionalDuration(row.ackP90)}</TableCell>
                      <TableCell className="text-right font-mono text-sm tabular-nums">
                        {row.acknowledgedPct == null ? "—" : formatPercent(row.acknowledgedPct)}
                      </TableCell>
                    </TableRow>
                  ))
                ) : (
                  <TableRow>
                    <TableCell colSpan={8} className="text-muted-foreground p-16 text-center text-sm">
                      No escalations in this range
                    </TableCell>
                  </TableRow>
                )}
              </TableBody>
            </Table>
          </div>
        </div>
      </div>

      <div className="grid grid-cols-1 gap-6">
        <div className="bg-card rounded-xl border p-6">
          <h2 className="text-foreground text-base font-semibold">Most-Escalated Topics</h2>
          <p className="text-muted-foreground mb-4 text-sm">
            Escalation tags ranked by total time spent in escalation (count × average), resolved escalations only. Avg Wait Before is the
            average time from a ticket opening to each manual escalation with the tag.
          </p>
          <div className="overflow-hidden rounded-lg border">
            <Table>
              <TableHeader className="bg-muted">
                <TableRow>
                  <TableHead className="w-12">#</TableHead>
                  <TableHead>Tag</TableHead>
                  <TableHead className="text-right">Escalations</TableHead>
                  <TableHead className="text-right">Avg Wait Before</TableHead>
                  <TableHead className="text-right">Avg In Escalation</TableHead>
                  <TableHead className="text-right">Total In Escalation</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {escalationTopics && escalationTopics.length > 0 ? (
                  escalationTopics.map((topic, index) => (
                    <TableRow key={topic.tag}>
                      <TableCell className="text-muted-foreground font-mono text-sm tabular-nums">{index + 1}</TableCell>
                      <TableCell className="text-foreground">{tagLabel(topic.tag)}</TableCell>
                      <TableCell className="text-right font-mono text-sm tabular-nums">{topic.escalations}</TableCell>
                      <TableCell className="text-right font-mono text-sm tabular-nums">
                        {formatOptionalDuration(topic.avgWaitSeconds)}
                      </TableCell>
                      <TableCell className="text-right font-mono text-sm tabular-nums">{formatDuration(topic.avgSeconds)}</TableCell>
                      <TableCell className="text-right font-mono text-sm font-semibold tabular-nums">
                        {formatDuration(topic.totalSeconds)}
                      </TableCell>
                    </TableRow>
                  ))
                ) : (
                  <TableRow>
                    <TableCell colSpan={6} className="text-muted-foreground p-16 text-center text-sm">
                      No resolved, tagged escalations in this range
                    </TableCell>
                  </TableRow>
                )}
              </TableBody>
            </Table>
          </div>
        </div>
      </div>
    </div>
  );
}
