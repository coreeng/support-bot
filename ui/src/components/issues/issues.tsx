"use client";

import { DateFilter, getDateRangeFromFilter, PRESET_DAYS } from "@/lib/dateRange";
import { enumValidator, isoDateValidator, useUrlParams } from "@/lib/hooks/useUrlParams";
import { useEffect, useMemo } from "react";
import IssuesFromTickets from "./IssuesFromTickets";

/** The longest range the issues API serves, in days counting both ends: a year, as the Last Year preset. */
const MAX_RANGE_DAYS = 366;
const DAY_MS = 24 * 60 * 60 * 1000;

/** The same choices as Home's date filter, so this tab never corrects a value Home set. */
const DATE_FILTERS = ["lastWeek", "last2Weeks", "lastMonth", "lastYear", "custom", "all"] as const satisfies readonly DateFilter[];

const LAST_YEAR = () =>
  getDateRangeFromFilter<DateFilter>({
    dateFilter: "lastYear",
    customDateRange: {},
    customValue: "custom",
    fallbackValue: "lastWeek",
    presetDays: PRESET_DAYS,
  });

/** The period to show: the whole period, or its last year when it is longer (All Time is the last year). */
export function withinAYear(range: { from?: string; to?: string }): { range: { from?: string; to?: string }; shortened: boolean } {
  if (!range.from && !range.to) return { range: LAST_YEAR(), shortened: true };
  if (!range.from || !range.to) return { range, shortened: false };
  const days = (Date.parse(range.to) - Date.parse(range.from)) / DAY_MS + 1;
  if (!(days > MAX_RANGE_DAYS)) return { range, shortened: false };
  const from = new Date(Date.parse(range.to) - (MAX_RANGE_DAYS - 1) * DAY_MS).toISOString().slice(0, 10);
  return { range: { from, to: range.to }, shortened: true };
}

/**
 * The Issues from Tickets tab on Home: the issues that tickets were linked to in Home's period. The issues API serves at most a
 * year, so a longer period, including All Time, shows its last year and says so.
 */
export default function IssuesTab() {
  const [params, setParams] = useUrlParams(
    { dateFilter: "lastWeek", dateFrom: "", dateTo: "" },
    {
      dateFilter: enumValidator(DATE_FILTERS, "lastWeek"),
      dateFrom: isoDateValidator,
      dateTo: isoDateValidator,
    }
  );
  // Safe to cast: the validator guarantees a valid value.
  const dateFilter = params.dateFilter as DateFilter;

  // Like the Tickets tab, correct the URL when a custom range is in the wrong order.
  useEffect(() => {
    if (params.dateFilter === "custom" && params.dateFrom && params.dateTo && params.dateFrom > params.dateTo) {
      setParams({ dateFilter: "lastWeek", dateFrom: "", dateTo: "" });
    }
  }, [params.dateFilter, params.dateFrom, params.dateTo, setParams]);

  const { range, shortened } = useMemo(
    () =>
      withinAYear(
        getDateRangeFromFilter({
          dateFilter,
          customDateRange: { start: params.dateFrom || undefined, end: params.dateTo || undefined },
          customValue: "custom",
          fallbackValue: "lastWeek",
          allValue: "all",
          presetDays: PRESET_DAYS,
        })
      ),
    [dateFilter, params.dateFrom, params.dateTo]
  );

  return (
    <div className="space-y-4">
      {shortened && (
        <p className="text-muted-foreground text-sm">Issues go back at most a year, so this shows the last year of the period.</p>
      )}
      <IssuesFromTickets dateRange={range} />
    </div>
  );
}
