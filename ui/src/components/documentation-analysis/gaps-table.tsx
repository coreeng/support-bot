"use client";

import ResultDetails, {
  ClassificationBadge,
  classificationLabel,
  NEW_PAGE_LABEL,
  noAreaLabel,
  OlderDocsBadge,
} from "@/components/documentation-analysis/result-details";
import { Button } from "@/components/ui/button";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import type { DocAnalysisData, DocAnalysisGap, DocAnalysisResult } from "@/lib/types/documentation-analysis";
import { cn, formatUtcDateTime } from "@/lib/utils";
import { ChevronDown, ChevronRight } from "lucide-react";
import { Fragment, useMemo, useState } from "react";

const PAGE_SIZE = 15;
const COLUMN_COUNT = 4;

function gapKey(gap: DocAnalysisGap): string {
  return JSON.stringify([gap.kind, gap.page ?? null, gap.area ?? null]);
}

function newest(tickets: DocAnalysisResult[]): string | undefined {
  return tickets.reduce<string | undefined>(
    (latest, ticket) => (!latest || ticket.raisedAt > latest ? ticket.raisedAt : latest),
    undefined
  );
}

/** Speaks for the whole window only once every ticket in it is classified. */
function noGapsMessage({ run, results, counts }: DocAnalysisData): string {
  if (run.state === "running" || run.state === "busy") return "No gap has been found yet. Gaps appear here as tickets are classified.";
  if (results.length === 0) return "No ticket in this window has been classified yet.";
  if (counts.unclassified > 0) return "No ticket classified so far is missing documentation or conflicts with it.";
  return "No ticket in this window is missing documentation or conflicts with it.";
}

/**
 * The window's missing and conflicting tickets by the page that needs work. A gap opens onto its
 * tickets, and a ticket onto its evidence.
 */
export default function GapsTable({ data, onOpenTicket }: { data: DocAnalysisData; onOpenTicket: (ticketId: string) => void }) {
  const [openGap, setOpenGap] = useState<string | null>(null);
  const [requestedPage, setRequestedPage] = useState(0);
  const [detailsTicketId, setDetailsTicketId] = useState<string | null>(null);
  const noArea = noAreaLabel(data.contextMode);

  const resultsById = useMemo(() => new Map(data.results.map((result) => [result.ticketId, result])), [data.results]);
  const gaps = useMemo(
    () =>
      data.gaps.map((gap) => ({
        gap,
        key: gapKey(gap),
        tickets: gap.ticketIds.flatMap((id) => resultsById.get(id) ?? []),
      })),
    [data.gaps, resultsById]
  );

  const totalPages = Math.max(1, Math.ceil(gaps.length / PAGE_SIZE));
  // The gaps shrink and grow while a run saves results, so a page past the end shows the last one.
  const page = Math.min(requestedPage, totalPages - 1);
  const rows = gaps.slice(page * PAGE_SIZE, (page + 1) * PAGE_SIZE);
  const ticketCount = gaps.reduce((sum, { gap }) => sum + gap.count, 0);

  const details = detailsTicketId ? (resultsById.get(detailsTicketId) ?? null) : null;
  // Forget a ticket whose result is gone, so its details do not open again when it is classified anew.
  if (detailsTicketId && !details) setDetailsTicketId(null);

  return (
    <div className="bg-card rounded-xl border p-6" data-testid="doc-analysis-gaps">
      <p className="text-muted-foreground mb-4 text-sm">
        Tickets that need the same work on the same page of the documentation, the gap with the most tickets first. A page&apos;s conflicts
        and its missing answers are separate gaps. Select a gap for its tickets.
      </p>

      {gaps.length === 0 ? (
        <p className="text-muted-foreground p-16 text-center text-sm">{noGapsMessage(data)}</p>
      ) : (
        <div className="space-y-4">
          <p className="text-muted-foreground text-right text-sm" data-testid="doc-analysis-gaps-count">
            <span className="font-mono tabular-nums">{gaps.length.toLocaleString()}</span> {gaps.length === 1 ? "gap" : "gaps"} from{" "}
            <span className="font-mono tabular-nums">{ticketCount.toLocaleString()}</span> {ticketCount === 1 ? "ticket" : "tickets"}
          </p>

          <div className="overflow-hidden rounded-lg border">
            <Table>
              <TableHeader className="bg-muted">
                <TableRow>
                  <TableHead>Page that needs work</TableHead>
                  <TableHead>Type</TableHead>
                  <TableHead className="text-right">Tickets</TableHead>
                  <TableHead>Latest ticket (UTC)</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {rows.map(({ gap, key, tickets }) => {
                  const open = openGap === key;
                  const toggle = () => setOpenGap(open ? null : key);
                  const latest = newest(tickets);
                  const label = gap.page ?? `${NEW_PAGE_LABEL} · ${gap.area ?? noArea}`;
                  return (
                    <Fragment key={key}>
                      <TableRow
                        data-testid="doc-analysis-gap-row"
                        tabIndex={0}
                        aria-expanded={open}
                        aria-label={`${open ? "Hide" : "Show"} the tickets of ${label}, ${classificationLabel(gap.kind)}`}
                        onClick={toggle}
                        onKeyDown={(event) => {
                          if (event.key === "Enter" || event.key === " ") {
                            event.preventDefault();
                            toggle();
                          }
                        }}
                        className="hover:bg-accent focus-visible:ring-ring cursor-pointer outline-none focus-visible:ring-2 focus-visible:ring-inset"
                      >
                        <TableCell>
                          <span className="flex items-center gap-2">
                            {open ? (
                              <ChevronDown className="text-muted-foreground h-4 w-4 shrink-0" />
                            ) : (
                              <ChevronRight className="text-muted-foreground h-4 w-4 shrink-0" />
                            )}
                            {gap.page ? (
                              <span className="font-mono text-xs break-all whitespace-normal">{gap.page}</span>
                            ) : (
                              <span>
                                {NEW_PAGE_LABEL} <span className="text-muted-foreground">· {gap.area ?? noArea}</span>
                              </span>
                            )}
                          </span>
                        </TableCell>
                        <TableCell>
                          <ClassificationBadge classification={gap.kind} />
                        </TableCell>
                        <TableCell className="text-right font-mono text-sm tabular-nums">{gap.count.toLocaleString()}</TableCell>
                        <TableCell className="text-sm whitespace-nowrap">{latest ? formatUtcDateTime(latest) : "—"}</TableCell>
                      </TableRow>
                      {open && (
                        <TableRow className="hover:bg-transparent" data-testid="doc-analysis-gap-tickets">
                          <TableCell colSpan={COLUMN_COUNT} className="bg-muted/40 p-2 whitespace-normal">
                            <ul className="animate-in fade-in slide-in-from-top-1 space-y-1 duration-[400ms]">
                              {tickets.map((ticket) => (
                                <li key={ticket.ticketId}>
                                  <Button
                                    type="button"
                                    variant="ghost"
                                    size="sm"
                                    aria-label={`Show the evidence for ticket ${ticket.ticketId}`}
                                    onClick={() => setDetailsTicketId(ticket.ticketId)}
                                    className="h-auto w-full justify-start gap-3 py-2 text-left font-normal whitespace-normal"
                                  >
                                    <span className="font-mono text-sm tabular-nums">#{ticket.ticketId}</span>
                                    <span className="min-w-0 flex-1">
                                      {ticket.gapTitle && <span className="text-foreground block font-medium">{ticket.gapTitle}</span>}
                                      <span className={cn("block", ticket.gapTitle && "text-muted-foreground")}>
                                        {ticket.question || "—"}
                                      </span>
                                    </span>
                                    {ticket.docsChanged && <OlderDocsBadge />}
                                    <span className="text-muted-foreground text-xs whitespace-nowrap">
                                      {formatUtcDateTime(ticket.raisedAt)}
                                    </span>
                                  </Button>
                                </li>
                              ))}
                            </ul>
                          </TableCell>
                        </TableRow>
                      )}
                    </Fragment>
                  );
                })}
              </TableBody>
            </Table>

            {totalPages > 1 && (
              <div className="flex items-center justify-end gap-4 border-t px-6 py-3">
                <span className="text-muted-foreground text-sm">
                  Page {page + 1} of {totalPages}
                </span>
                <Button variant="outline" size="sm" disabled={page === 0} onClick={() => setRequestedPage(page - 1)}>
                  Previous
                </Button>
                <Button variant="outline" size="sm" disabled={page >= totalPages - 1} onClick={() => setRequestedPage(page + 1)}>
                  Next
                </Button>
              </div>
            )}
          </div>
        </div>
      )}

      <ResultDetails
        result={details}
        contextMode={data.contextMode}
        onClose={() => setDetailsTicketId(null)}
        onOpenTicket={(ticketId) => {
          setDetailsTicketId(null);
          onOpenTicket(ticketId);
        }}
      />
    </div>
  );
}
