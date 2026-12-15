"use client";

import ResultDetails, {
  CLASSIFICATION_LABELS,
  ClassificationBadge,
  noAreaLabel,
  OlderDocsBadge,
} from "@/components/documentation-analysis/result-details";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { SingleSelectFilter } from "@/components/ui/single-select-filter";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { enumValidator, nonNegativeIntValidator } from "@/lib/hooks/useUrlParams";
import type { DocAnalysisData, DocAnalysisResult, DocClassification } from "@/lib/types/documentation-analysis";
import { formatUtcDateTime } from "@/lib/utils";
import { useEffect, useMemo, useState } from "react";

const CLASSIFICATIONS = ["incorrect", "missing", "correct", "not_applicable"] as const satisfies readonly DocClassification[];
const NO_AREA_VALUE = "__no_area__";
const PAGE_SIZE = 15;
const COLUMN_COUNT = 7;

export type ResultParams = {
  classification: string;
  area: string;
  tag: string;
  page: string;
};

/** The URL parameters the table reads and writes, for `useUrlParams`. */
export const RESULT_PARAM_DEFAULTS: ResultParams = { classification: "", area: "", tag: "", page: "0" };

// Areas and tags come from the results, which load after the validators are captured, so only the
// fixed values are checked here.
export const RESULT_PARAM_VALIDATORS = {
  classification: enumValidator(["", ...CLASSIFICATIONS] as const, ""),
  page: nonNegativeIntValidator,
};

function countedArea(result: DocAnalysisResult): string {
  return result.area ?? NO_AREA_VALUE;
}

type Option = { label: string; value: string };

// A filter from the link stays selected even when no ticket matches it yet. Ignoring it instead
// would list every ticket and then narrow the table by itself once a run saves a match.
function withSelected(options: Option[], selected: string | undefined, label = selected): Option[] {
  if (!selected || options.some((option) => option.value === selected)) return options;
  return [...options, { label: label ?? selected, value: selected }];
}

/**
 * The window's classified tickets, a page at a time. A row opens the ticket's evidence, read from
 * the latest reply so that it stays current while a run is saving results.
 */
export default function ResultsTable({
  data,
  params,
  onChange,
  onOpenTicket,
}: {
  data: DocAnalysisData;
  params: ResultParams;
  onChange: (updates: Partial<ResultParams>) => void;
  onOpenTicket: (ticketId: string) => void;
}) {
  const [detailsTicketId, setDetailsTicketId] = useState<string | null>(null);
  const noArea = noAreaLabel(data.contextMode);

  const areaOptions = useMemo(() => {
    const areas = new Set(data.results.map(countedArea));
    const named = [...areas].filter((area) => area !== NO_AREA_VALUE).sort((a, b) => a.localeCompare(b));
    return [
      ...named.map((area) => ({ label: area, value: area })),
      ...(areas.has(NO_AREA_VALUE) ? [{ label: noArea, value: NO_AREA_VALUE }] : []),
    ];
  }, [data.results, noArea]);
  const tagOptions = useMemo(
    () =>
      [...new Set(data.results.flatMap((result) => result.tags))]
        .sort((a, b) => a.localeCompare(b))
        .map((tag) => ({ label: tag, value: tag })),
    [data.results]
  );

  const classification = params.classification || undefined;
  const area = params.area || undefined;
  const tag = params.tag || undefined;

  const shown = useMemo(
    () =>
      data.results.filter(
        (result) =>
          (!classification || result.classification === classification) &&
          (!area || countedArea(result) === area) &&
          (!tag || result.tags.includes(tag))
      ),
    [data.results, classification, area, tag]
  );
  const totalPages = Math.max(1, Math.ceil(shown.length / PAGE_SIZE));
  const page = Math.min(Number(params.page) || 0, totalPages - 1);
  const rows = shown.slice(page * PAGE_SIZE, (page + 1) * PAGE_SIZE);

  // A page past the end is put right in the link too, or the table would jump forward by itself
  // as a run saves more results.
  const requestedPage = Number(params.page) || 0;
  useEffect(() => {
    if (requestedPage !== page) onChange({ page: String(page) });
  }, [requestedPage, page, onChange]);

  const details = detailsTicketId ? (data.results.find((result) => result.ticketId === detailsTicketId) ?? null) : null;
  // Forget a ticket whose result is gone, so its details do not open again when it is classified anew.
  if (detailsTicketId && !details) setDetailsTicketId(null);
  const runActive = data.run.state === "running" || data.run.state === "busy";

  return (
    <div className="bg-card rounded-xl border p-6" data-testid="doc-analysis-results">
      <div className="mb-4">
        <h2 className="text-foreground text-base font-semibold">Tickets</h2>
        <p className="text-muted-foreground text-sm">
          Conflicts and missing documentation first, newest first within each. Select a row for the evidence.
        </p>
      </div>

      {data.results.length === 0 ? (
        <p className="text-muted-foreground p-16 text-center text-sm">
          {runActive
            ? "No ticket has been classified yet. Results appear here as they are saved."
            : "No ticket in this window has been classified yet."}
        </p>
      ) : (
        <div className="space-y-4">
          <div className="flex flex-wrap items-center gap-2" data-testid="doc-analysis-filters">
            <SingleSelectFilter
              title="Classification"
              value={classification}
              onChange={(value) => onChange({ classification: value ?? "", page: "0" })}
              options={CLASSIFICATIONS.map((value) => ({ label: CLASSIFICATION_LABELS[value], value }))}
              showSearch={false}
            />
            <SingleSelectFilter
              title="Area"
              value={area}
              onChange={(value) => onChange({ area: value ?? "", page: "0" })}
              options={withSelected(areaOptions, area, area === NO_AREA_VALUE ? noArea : area)}
            />
            <SingleSelectFilter
              title="Tag"
              value={tag}
              onChange={(value) => onChange({ tag: value ?? "", page: "0" })}
              options={withSelected(tagOptions, tag)}
            />
            <span className="text-muted-foreground ml-auto text-sm" data-testid="doc-analysis-results-count">
              {shown.length === data.results.length ? (
                <>
                  <span className="font-mono tabular-nums">{shown.length.toLocaleString()}</span> classified
                </>
              ) : (
                <>
                  <span className="font-mono tabular-nums">{shown.length.toLocaleString()}</span> of{" "}
                  <span className="font-mono tabular-nums">{data.results.length.toLocaleString()}</span> classified
                </>
              )}
            </span>
          </div>

          <div className="overflow-hidden rounded-lg border">
            <Table>
              <TableHeader className="bg-muted">
                <TableRow>
                  <TableHead>Classification</TableHead>
                  <TableHead>Ticket</TableHead>
                  <TableHead>Question</TableHead>
                  <TableHead>Area</TableHead>
                  <TableHead>Tags</TableHead>
                  <TableHead>Page</TableHead>
                  <TableHead>Raised (UTC)</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {rows.length === 0 ? (
                  <TableRow>
                    <TableCell colSpan={COLUMN_COUNT} className="text-muted-foreground p-16 text-center text-sm">
                      No ticket matches these filters.
                    </TableCell>
                  </TableRow>
                ) : (
                  rows.map((result) => (
                    <TableRow
                      key={result.ticketId}
                      data-testid="doc-analysis-result"
                      tabIndex={0}
                      aria-label={`Show the evidence for ticket ${result.ticketId}`}
                      onClick={() => setDetailsTicketId(result.ticketId)}
                      onKeyDown={(event) => {
                        if (event.key === "Enter" || event.key === " ") {
                          event.preventDefault();
                          setDetailsTicketId(result.ticketId);
                        }
                      }}
                      className="hover:bg-accent focus-visible:ring-ring cursor-pointer outline-none focus-visible:ring-2 focus-visible:ring-inset"
                    >
                      <TableCell>
                        <span className="flex flex-col items-start gap-1">
                          <ClassificationBadge classification={result.classification} />
                          {result.docsChanged && <OlderDocsBadge />}
                        </span>
                      </TableCell>
                      <TableCell className="font-mono text-sm tabular-nums">#{result.ticketId}</TableCell>
                      <TableCell className="max-w-md min-w-64 align-top whitespace-normal">
                        <span className="line-clamp-2">{result.question || "—"}</span>
                      </TableCell>
                      <TableCell className={result.area ? undefined : "text-muted-foreground"}>{result.area ?? noArea}</TableCell>
                      <TableCell>
                        {result.tags.length > 0 ? (
                          <span className="flex max-w-56 flex-wrap gap-1">
                            {result.tags.map((value) => (
                              <Badge key={value} variant="outline" className="font-normal">
                                {value}
                              </Badge>
                            ))}
                          </span>
                        ) : (
                          "—"
                        )}
                      </TableCell>
                      <TableCell className="font-mono text-xs">
                        {result.docPaths.length > 0 ? (
                          <span className="flex items-center gap-1">
                            <span className="max-w-56 truncate" title={result.docPaths[0]}>
                              {result.docPaths[0]}
                            </span>
                            {result.docPaths.length > 1 && (
                              <span className="text-muted-foreground tabular-nums">+{result.docPaths.length - 1}</span>
                            )}
                          </span>
                        ) : (
                          "—"
                        )}
                      </TableCell>
                      <TableCell className="text-sm whitespace-nowrap">{formatUtcDateTime(result.raisedAt)}</TableCell>
                    </TableRow>
                  ))
                )}
              </TableBody>
            </Table>

            {totalPages > 1 && (
              <div className="flex items-center justify-end gap-4 border-t px-6 py-3">
                <span className="text-muted-foreground text-sm">
                  Page {page + 1} of {totalPages}
                </span>
                <Button variant="outline" size="sm" disabled={page === 0} onClick={() => onChange({ page: String(page - 1) })}>
                  Previous
                </Button>
                <Button variant="outline" size="sm" disabled={page >= totalPages - 1} onClick={() => onChange({ page: String(page + 1) })}>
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
