// src/components/dashboards/EscalationJourney.tsx
import type { EscalationAckPercentiles, TimeBeforeEscalation } from "@/lib/types/dashboard";
import { formatDuration, formatPercent, formatTicketCount } from "@/lib/utils";
import { ChevronRight } from "lucide-react";
import React from "react";

interface EscalationJourneyProps {
  /**
   * Tickets opened in the range, and how many of them were escalated (to the chosen team, if any); undefined until
   * the rate has loaded.
   */
  tickets: number | undefined;
  escalatedTickets: number | undefined;
  /** "escalated" or "escalated to <team>". */
  escalatedWording: string;
  /** True when no receiving team is chosen, so the rate counts manual and automatic escalations alike. */
  allTeams: boolean;
  timeBeforeEscalation: TimeBeforeEscalation | undefined;
  ackPercentiles: EscalationAckPercentiles | undefined;
  /** False while acknowledgements aren't captured: the two acknowledgement tiles are left out. */
  showAcknowledgement: boolean;
}

interface JourneyTileProps {
  label: string;
  value: string;
  /** Names what the value is, e.g. "P50"; shown beside it. */
  valueCaption?: string;
  /** "P90 <time>", shown under a duration. */
  within?: string;
  description: string;
}

function JourneyTile({ label, value, valueCaption, within, description }: JourneyTileProps) {
  return (
    <div className="bg-card rounded-xl border p-6">
      <p className="text-muted-foreground mb-2 text-sm font-medium">{label}</p>
      <p className="flex items-baseline gap-2">
        <span className="text-foreground font-mono text-3xl font-semibold tracking-tight tabular-nums">{value}</span>
        {valueCaption && <span className="text-muted-foreground text-sm">{valueCaption}</span>}
      </p>
      {within && <p className="text-muted-foreground mt-1 font-mono text-sm tabular-nums">{within}</p>}
      <p className="text-muted-foreground mt-3 text-sm">{description}</p>
    </div>
  );
}

function Step() {
  return (
    <div className="text-muted-foreground hidden items-center xl:flex" aria-hidden="true">
      <ChevronRight className="h-5 w-5" />
    </div>
  );
}

/** P50 as the value and P90 underneath; a dash when nothing was measured. */
function durations(count: number, p50: number | null | undefined, p90: number | null | undefined) {
  if (count <= 0 || p50 == null) {
    return { value: "—", valueCaption: undefined, within: undefined };
  }
  return {
    value: formatDuration(p50),
    valueCaption: "P50",
    within: p90 == null ? undefined : `P90 ${formatDuration(p90)}`,
  };
}

/**
 * The escalation journey, read left to right: how often tickets escalate, how long they wait first, how long the
 * escalated team takes to respond, and how long from that response to resolution. The last two show only while
 * acknowledgements are captured. Times are business time.
 */
export function EscalationJourney({
  tickets,
  escalatedTickets,
  escalatedWording,
  allTeams,
  timeBeforeEscalation,
  ackPercentiles,
  showAcknowledgement,
}: EscalationJourneyProps) {
  const waited = timeBeforeEscalation?.escalations ?? 0;
  const toEscalate = durations(waited, timeBeforeEscalation?.p50, timeBeforeEscalation?.p90);

  const acknowledged = ackPercentiles?.acknowledged ?? 0;
  const manual = ackPercentiles?.total ?? 0;
  const resolvedWithoutAck = ackPercentiles?.resolvedWithoutAck ?? 0;
  const toAcknowledge = durations(acknowledged, ackPercentiles?.p50, ackPercentiles?.p90);

  const resolvedAfterAck = ackPercentiles?.resolvedAfterAck ?? 0;
  const toResolve = durations(resolvedAfterAck, ackPercentiles?.ackToResolvedP50, ackPercentiles?.ackToResolvedP90);

  const escalationTiles: JourneyTileProps[] = [
    {
      label: "Escalation rate",
      value: tickets && escalatedTickets !== undefined ? formatPercent(escalatedTickets / tickets) : "—",
      // Show the counts only once they've loaded, so a pending or failed request doesn't read as "0 of 0".
      description:
        tickets !== undefined && escalatedTickets !== undefined
          ? `${escalatedTickets} of ${formatTicketCount(tickets)} opened in this range ${escalatedTickets === 1 ? "was" : "were"} ${escalatedWording}${allTeams ? ", manually or automatically" : ""}`
          : `Tickets opened in this range that were ${escalatedWording}${allTeams ? ", manually or automatically" : ""}`,
    },
    {
      label: "Time to escalate",
      ...toEscalate,
      description: "From a ticket opening to its first manual escalation",
    },
  ];
  const ackTiles: JourneyTileProps[] = [
    {
      label: "Time to acknowledge",
      ...toAcknowledge,
      // Show the counts only once they've loaded, so a pending or failed request doesn't read as "0 of 0".
      description: ackPercentiles
        ? `From a manual escalation to the escalated team's first reply or reaction. ${acknowledged} of ${manual} ${manual === 1 ? "was" : "were"} acknowledged, ${resolvedWithoutAck} resolved without an ack`
        : "From a manual escalation to the escalated team's first reply or reaction",
    },
    {
      label: "Acknowledged to resolved",
      ...toResolve,
      description: ackPercentiles
        ? `From the team's first response to the escalation resolving. Based on ${resolvedAfterAck} ${resolvedAfterAck === 1 ? "escalation that was" : "escalations that were"} acknowledged and resolved`
        : "From the team's first response to the escalation resolving",
    },
  ];
  const tiles = showAcknowledgement ? [...escalationTiles, ...ackTiles] : escalationTiles;

  return (
    <div
      className={
        showAcknowledgement
          ? "grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-[1fr_auto_1fr_auto_1fr_auto_1fr]"
          : "grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-[1fr_auto_1fr]"
      }
    >
      {tiles.map((tile, index) => (
        <React.Fragment key={tile.label}>
          {index > 0 && <Step />}
          <JourneyTile {...tile} />
        </React.Fragment>
      ))}
    </div>
  );
}
