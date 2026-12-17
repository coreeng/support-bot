"use client";

import EditTicketModal from "@/components/tickets/EditTicketModal";
import { Button } from "@/components/ui/button";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { useEscalationTeams, useTenantTeams } from "@/lib/hooks";
import type { LinkedIssue } from "@/lib/types";
import { useQueryClient } from "@tanstack/react-query";
import { ExternalLink, Ticket } from "lucide-react";
import { useMemo, useState } from "react";
import { escalatedTeamsOf, teamsOf } from "./issueScope";

const PAGE_SIZE = 10;

interface LinkedIssuesProps {
  /** The issues to list, already narrowed by the page's filters. */
  issues: LinkedIssue[];
  /** Whether any ticket was linked in the period, before the filters: tells "nothing linked" from "nothing matches". */
  anyLinked: boolean;
}

/** The card listing each linked issue with its tickets, ten to a page. */
export default function LinkedIssues(props: LinkedIssuesProps) {
  return (
    <div className="bg-card rounded-xl border p-6">
      <h2 className="text-foreground text-base font-semibold">Issues and Their Tickets</h2>
      <p className="text-muted-foreground mb-4 text-sm">The issues shared by the most tickets come first. Click a ticket to open it.</p>
      <LinkedIssuesTable {...props} />
    </div>
  );
}

function LinkedIssuesTable({ issues, anyLinked }: LinkedIssuesProps) {
  const { data: teams } = useTenantTeams();
  const { data: escalationTeams } = useEscalationTeams();
  const queryClient = useQueryClient();
  const [selectedTicketId, setSelectedTicketId] = useState<string | null>(null);

  // Issues shared by the most tickets first (outages, duplicates), then the most recently linked.
  const sorted = useMemo(
    () =>
      [...issues].sort(
        (a, b) => b.tickets.length - a.tickets.length || new Date(b.lastLinkedAt).getTime() - new Date(a.lastLinkedAt).getTime()
      ),
    [issues]
  );

  // Back to the first page whenever the issues change: a new period, or a filter.
  const [pageState, setPageState] = useState({ page: 1, issues });
  const totalPages = Math.max(1, Math.ceil(sorted.length / PAGE_SIZE));
  const currentPage = Math.min(pageState.issues === issues ? pageState.page : 1, totalPages);
  const pageItems = sorted.slice((currentPage - 1) * PAGE_SIZE, currentPage * PAGE_SIZE);
  const goToPage = (page: number) => setPageState({ page, issues });

  const teamLabel = (code: string) => teams?.find((t) => t.name === code)?.label || code;
  const escalationTeamLabel = (code: string) => escalationTeams?.find((t) => t.name === code)?.label || code;

  return (
    <div className="overflow-hidden rounded-lg border">
      {!anyLinked ? (
        <div className="text-muted-foreground p-16 text-center text-sm">No tickets were linked to an issue in this period.</div>
      ) : sorted.length === 0 ? (
        <div className="text-muted-foreground p-16 text-center text-sm">No issues match the filters.</div>
      ) : (
        <Table>
          <TableHeader className="bg-muted">
            <TableRow>
              <TableHead>Issue</TableHead>
              <TableHead>Tickets</TableHead>
              <TableHead>Teams Affected</TableHead>
              <TableHead>Escalated To</TableHead>
              <TableHead className="text-right">Last Linked</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {pageItems.map((issue) => {
              const teamCodes = teamsOf(issue);
              const escalatedTo = escalatedTeamsOf(issue);
              return (
                <TableRow key={issue.url}>
                  <TableCell>
                    <a
                      href={issue.url}
                      target="_blank"
                      rel="noopener noreferrer"
                      className="text-primary inline-flex items-center gap-1.5 font-medium hover:underline"
                    >
                      <ExternalLink className="h-3.5 w-3.5" />
                      {issue.label}
                    </a>
                  </TableCell>
                  <TableCell>
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span className="text-foreground mr-1 font-mono text-sm tabular-nums">{issue.tickets.length}</span>
                      {issue.tickets.map((t) => (
                        <Button
                          key={t.id}
                          variant="outline"
                          size="sm"
                          className="text-primary hover:text-primary h-6 gap-1 px-2 font-mono text-xs tabular-nums hover:underline"
                          aria-label={`Open ticket #${t.id}`}
                          title={`Open ticket #${t.id}`}
                          onClick={() => setSelectedTicketId(t.id)}
                        >
                          <Ticket className="h-3 w-3" />#{t.id}
                        </Button>
                      ))}
                    </div>
                  </TableCell>
                  <TableCell className="text-foreground">
                    {teamCodes.length ? (
                      <>
                        <span className="mr-2 font-mono text-sm tabular-nums">{teamCodes.length}</span>
                        {teamCodes.map(teamLabel).join(", ")}
                      </>
                    ) : (
                      "-"
                    )}
                  </TableCell>
                  <TableCell className="text-foreground">
                    {escalatedTo.length ? escalatedTo.map(escalationTeamLabel).join(", ") : "-"}
                  </TableCell>
                  <TableCell className="text-muted-foreground text-right">{new Date(issue.lastLinkedAt).toLocaleDateString()}</TableCell>
                </TableRow>
              );
            })}
          </TableBody>
        </Table>
      )}

      {totalPages > 1 && (
        <div className="flex items-center justify-end gap-4 border-t px-6 py-3">
          <span className="text-muted-foreground text-sm">
            Page {currentPage} of {totalPages}
          </span>
          <Button variant="outline" size="sm" disabled={currentPage === 1} onClick={() => goToPage(currentPage - 1)}>
            Previous
          </Button>
          <Button variant="outline" size="sm" disabled={currentPage === totalPages} onClick={() => goToPage(currentPage + 1)}>
            Next
          </Button>
        </div>
      )}

      <EditTicketModal
        ticketId={selectedTicketId}
        open={!!selectedTicketId}
        onOpenChange={(open) => !open && setSelectedTicketId(null)}
        onSuccess={() => {
          queryClient.invalidateQueries({ queryKey: ["issue-links"] });
          queryClient.invalidateQueries({ queryKey: ["tickets"] });
          queryClient.invalidateQueries({ queryKey: ["ticket", selectedTicketId] });
        }}
      />
    </div>
  );
}
