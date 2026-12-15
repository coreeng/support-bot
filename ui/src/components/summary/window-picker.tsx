"use client";

import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { enumValidator, isoDateValidator } from "@/lib/hooks/useUrlParams";
import { MAX_SUMMARY_WINDOW_DAYS, presetWindow, summaryWindowProblem, type SummaryWindowPreset } from "@/lib/utils/summary-window";
import { useState } from "react";

/**
 * The presets the window picker offers. Each named one is a whole business period before the current
 * one (see `presetWindow`); the default is the two weeks before this one.
 */
const SUMMARY_PRESETS = ["lastWeek", "last2Weeks", "lastMonth", "custom"] as const satisfies readonly SummaryPreset[];
export type SummaryPreset = SummaryWindowPreset | "custom";

const DEFAULT_PRESET: SummaryWindowPreset = "last2Weeks";

export const PRESET_LABELS: Record<SummaryPreset, string> = {
  lastWeek: "Last week",
  last2Weeks: "Last 2 weeks",
  lastMonth: "Last month",
  custom: "Custom range",
};

export type WindowParams = {
  dateFilter: string;
  dateFrom: string;
  dateTo: string;
};

/** The URL parameters the window picker reads and writes, for `useUrlParams`. */
export const WINDOW_PARAM_DEFAULTS: WindowParams = { dateFilter: DEFAULT_PRESET, dateFrom: "", dateTo: "" };

export const WINDOW_PARAM_VALIDATORS = {
  dateFilter: enumValidator(SUMMARY_PRESETS, DEFAULT_PRESET),
  dateFrom: isoDateValidator,
  dateTo: isoDateValidator,
};

/**
 * The window to load. Falls back to the default preset while a custom range is incomplete or
 * invalid, so the page always has a window to load rather than sitting empty. `latestDay` is the
 * last day a custom range may end on, when the endpoint has one.
 */
export function chosenWindow({ dateFilter, dateFrom, dateTo }: WindowParams, latestDay?: string): { from: string; to: string } {
  if (dateFilter === "custom" && dateFrom && dateTo && summaryWindowProblem(dateFrom, dateTo, latestDay) === null) {
    return { from: dateFrom, to: dateTo };
  }
  const preset = dateFilter === "custom" ? DEFAULT_PRESET : (dateFilter as SummaryWindowPreset);
  return presetWindow(preset);
}

/**
 * Formats an inclusive date window compactly, sharing whatever the two ends have in common:
 * "12 – 25 Aug 2026", "28 Jul – 25 Aug 2026", "28 Dec 2025 – 10 Jan 2026".
 */
export function formatWindow(from: string, to: string): string {
  const start = new Date(`${from}T12:00:00Z`);
  const end = new Date(`${to}T12:00:00Z`);
  if (isNaN(start.getTime()) || isNaN(end.getTime())) return `${from} – ${to}`;

  const part = (date: Date, options: Intl.DateTimeFormatOptions) =>
    new Intl.DateTimeFormat("en-GB", { ...options, timeZone: "UTC" }).format(date);
  const full = { day: "numeric", month: "short", year: "numeric" } as const;

  if (start.getUTCFullYear() !== end.getUTCFullYear()) return `${part(start, full)} – ${part(end, full)}`;
  if (start.getUTCMonth() !== end.getUTCMonth()) return `${part(start, { day: "numeric", month: "short" })} – ${part(end, full)}`;
  return `${part(start, { day: "numeric" })} – ${part(end, full)}`;
}

/**
 * The preset whose business period is exactly this window, or `custom` when none is.
 * Deriving the label from the window on screen keeps it honest while a newly chosen preset is
 * still loading and the previous window's figures are shown in its place.
 */
export function presetForWindow(from: string, to: string): SummaryPreset {
  for (const preset of SUMMARY_PRESETS) {
    if (preset === "custom") continue;
    const window = presetWindow(preset);
    if (window.from === from && window.to === to) return preset;
  }
  return "custom";
}

/** Inline guidance next to the custom range inputs; nothing while the range is valid or incomplete. */
const RANGE_PROBLEM_LABELS = {
  inverted: "Invalid range: end date is before start date",
  tooLong: `Invalid range: ${MAX_SUMMARY_WINDOW_DAYS} days at most`,
  afterLatestDay: "Invalid range: end date is after today",
} as const;

/**
 * The preset dropdown, with from/to inputs for a custom range. `latestDay` (`YYYY-MM-DD`, today in
 * UTC on a page that passes it) caps the date inputs, for an endpoint that refuses a later end.
 *
 * By default every edit is passed on at once. With `apply`, for a page whose request starts paid
 * work, a preset is still passed on when chosen, but a custom range only by its Apply button (or
 * Enter): choosing Custom opens the inputs on `apply.window`, the window on screen, and edits stay
 * in the picker until applied.
 */
export function WindowPicker({
  params,
  onChange,
  testId,
  latestDay,
  apply,
}: {
  params: WindowParams;
  onChange: (updates: Partial<WindowParams>) => void;
  testId: string;
  latestDay?: string;
  apply?: { window: { from: string; to: string } };
}) {
  // A custom range being edited and not yet applied; only used with `apply`.
  const [draft, setDraft] = useState<{ from: string; to: string } | null>(null);
  const editing = apply !== undefined && draft !== null;
  const dateFrom = editing ? draft.from : params.dateFrom;
  const dateTo = editing ? draft.to : params.dateTo;

  // Mirrors the backend's window rules, so a range it would reject with 400 is never requested.
  const rangeProblem = dateFrom && dateTo ? summaryWindowProblem(dateFrom, dateTo, latestDay) : null;
  const custom = editing || params.dateFilter === "custom";
  // Applying the window already on screen would change nothing.
  const onScreen = apply !== undefined && dateFrom === apply.window.from && dateTo === apply.window.to;
  const canApply = Boolean(dateFrom && dateTo) && rangeProblem === null && !onScreen;

  const choosePreset = (value: string) => {
    if (apply === undefined) {
      onChange(value !== "custom" ? { dateFilter: value, dateFrom: "", dateTo: "" } : { dateFilter: value });
    } else if (value === "custom") {
      setDraft({ from: params.dateFrom || apply.window.from, to: params.dateTo || apply.window.to });
    } else {
      setDraft(null);
      onChange({ dateFilter: value, dateFrom: "", dateTo: "" });
    }
  };
  const editDate = (updates: { from?: string; to?: string }) => {
    if (apply === undefined) {
      onChange({ ...(updates.from !== undefined && { dateFrom: updates.from }), ...(updates.to !== undefined && { dateTo: updates.to }) });
    } else {
      setDraft({ from: dateFrom, to: dateTo, ...updates });
    }
  };
  const applyRange = () => {
    if (!canApply) return;
    setDraft(null);
    onChange({ dateFilter: "custom", dateFrom, dateTo });
  };

  const inputs = (
    <>
      <Input
        type="date"
        aria-label="From date"
        value={dateFrom}
        max={latestDay}
        onChange={(event) => editDate({ from: event.target.value })}
        className="w-[150px]"
      />
      <Input
        type="date"
        aria-label="To date"
        value={dateTo}
        max={latestDay}
        onChange={(event) => editDate({ to: event.target.value })}
        className="w-[150px]"
      />
    </>
  );

  return (
    <>
      <Select value={custom ? "custom" : params.dateFilter} onValueChange={choosePreset}>
        <SelectTrigger className="w-[160px]" data-testid={testId}>
          <SelectValue />
        </SelectTrigger>
        <SelectContent>
          <SelectItem value="lastWeek">Last Week</SelectItem>
          <SelectItem value="last2Weeks">Last 2 Weeks</SelectItem>
          <SelectItem value="lastMonth">Last Month</SelectItem>
          <SelectItem value="custom">Custom</SelectItem>
        </SelectContent>
      </Select>
      {custom &&
        (apply === undefined ? (
          inputs
        ) : (
          <form
            className="flex flex-wrap items-center gap-2"
            onSubmit={(event) => {
              event.preventDefault();
              applyRange();
            }}
          >
            {inputs}
            <Button type="submit" variant="outline" size="sm" disabled={!canApply}>
              Apply
            </Button>
          </form>
        ))}
      {custom && rangeProblem !== null && (
        <span className="text-destructive text-xs font-medium" role="alert">
          {RANGE_PROBLEM_LABELS[rangeProblem]}
        </span>
      )}
    </>
  );
}
