/**
 * Wire types for the Documentation Analysis page (`GET /documentation-analysis`).
 * Mirrors `com.coreeng.supportbot.docanalysis.rest.DocAnalysisUI`. A field the backend has no
 * value for is left out of the JSON, never sent as `null`.
 */

export type DocClassification = "incorrect" | "missing" | "correct" | "not_applicable";

export interface DocAnalysisCounts {
  /** Closed tickets in the window. */
  total: number;
  correct: number;
  missing: number;
  incorrect: number;
  notApplicable: number;
  /** Tickets without a current result; the classifications and this sum to `total`. */
  unclassified: number;
  /** Those of `unclassified` whose last attempt failed. */
  failed: number;
  /**
   * Those of `failed` whose last attempt was `undetermined`: the model could not tell from the areas
   * it was given, so with `routed` the areas picked missed the answer.
   */
  undetermined: number;
  /** The classified tickets whose result has `docsChanged`. */
  docsChanged: number;
}

export interface DocAnalysisAreaCounts {
  /** Absent for the tickets that count under no area; that entry comes last. */
  area?: string;
  total: number;
  correct: number;
  missing: number;
  incorrect: number;
  notApplicable: number;
}

export interface DocAnalysisPageGroup {
  page: string;
  count: number;
  correct: number;
  incorrect: number;
  /** In the order of `results`. */
  ticketIds: string[];
}

export interface DocAnalysisAreaGroup {
  /** Absent for the tickets that count under no area; that entry comes last. */
  area?: string;
  count: number;
  /** In the order of `results`. */
  ticketIds: string[];
}

/** The tickets that need work on one page, or that need a new page in one area. */
export interface DocAnalysisGap {
  kind: "missing" | "incorrect";
  /**
   * The page that needs work: for `missing` the one the answers should be added to, for `incorrect`
   * the one cited. Absent when the tickets need a page that does not exist yet.
   */
  page?: string;
  /** Sent only without a `page`: the area the tickets count under; absent for none. */
  area?: string;
  count: number;
  /** In the order of `results`. */
  ticketIds: string[];
}

export interface DocAnalysisResult {
  ticketId: string;
  channelId: string;
  /** Slack timestamp of the thread's opening message. */
  queryTs: string;
  raisedAt: string;
  classification: DocClassification;
  question: string;
  /** What support answered, when the model gave it. */
  answerSummary?: string;
  tags: string[];
  /** The one page cited for `correct` and `incorrect`; the closest pages, if any, for `missing`. */
  docPaths: string[];
  /** For `missing`, the page the answer should be added to; absent when it needs a new page. */
  gapPage?: string;
  /** For `missing`, a heading for what should be written, when the model gave one. */
  gapTitle?: string;
  /** The quoted passage of the cited page, for `correct` and `incorrect`. */
  evidenceQuote?: string;
  rationale: string;
  /** The area the ticket counts under; absent for none. */
  area?: string;
  /** The areas the ticket counts under, `area` first. */
  areas: string[];
  /** The documentation version the result was made against. */
  docsVersion?: string;
  /**
   * The source now holds another version than `docsVersion`, so a `missing` result may be answered
   * now and `docPaths` may name pages that changed. False while the source holds nothing.
   */
  docsChanged: boolean;
  analysedAt: string;
}

export type DocAnalysisRunState =
  | "running"
  | "busy"
  | "idle"
  | "source_unavailable"
  | "provider_outage"
  /** The provider rejected every request of five tickets in a row: the model, a gateway or a setting needs fixing. */
  | "provider_rejecting"
  | "slack_outage"
  | "daily_limit_reached"
  | "failed"
  | "no_prompt";

export interface DocAnalysisProgress {
  /** The run's window, which for `busy` is another window than the one requested. */
  from: string;
  to: string;
  /** Tickets attempted so far. */
  done: number;
  /** Tickets due when the run started; zero until it has counted them. */
  total: number;
}

export interface DocAnalysisRun {
  state: DocAnalysisRunState;
  progress?: DocAnalysisProgress;
  /** Why the source is unavailable; safe to show. */
  reason?: string;
  /** When a run stopped for anything but the daily limit: no run starts before it. */
  retryAt?: string;
}

export interface DocAnalysisDocumentation {
  version: string;
  refreshedAt: string;
}

/** How pages were chosen for the results shown. Any other value is shown as `whole` is. */
export type DocAnalysisContextMode = "whole" | "routed" | (string & {});

export interface DocAnalysisData {
  from: string;
  to: string;
  /**
   * With `routed`, a ticket with no area is one for which the routing call picked none, so it was
   * judged without any area's pages being read.
   */
  contextMode: DocAnalysisContextMode;
  counts: DocAnalysisCounts;
  areas: DocAnalysisAreaCounts[];
  citedPages: DocAnalysisPageGroup[];
  missingByArea: DocAnalysisAreaGroup[];
  /**
   * The `missing` and `incorrect` results by the page that needs work, largest first. A gap holds
   * only tickets of the window.
   */
  gaps: DocAnalysisGap[];
  /** `incorrect`, then `missing`, `correct` and `not_applicable`; newest first within each. */
  results: DocAnalysisResult[];
  run: DocAnalysisRun;
  /** Absent while the documentation source holds nothing yet. */
  documentation?: DocAnalysisDocumentation;
}

export interface DocAnalysisStatus {
  enabled: boolean;
}

/** A prompt the analysis sends. Its `key` names it to the backend. */
export interface DocAnalysisPrompt {
  key: string;
  /** The version in use, sent back with a save. Absent when no version is in use. */
  version?: number;
  /** The text in use; empty when no version is. */
  content: string;
}

export interface DocAnalysisPrompts {
  /** The prompts the analysis sends as it is configured. */
  prompts: DocAnalysisPrompt[];
  /** The longest text a save accepts. */
  maxCharacters: number;
  /** The saves of one prompt accepted in any 24 hours. */
  maxSavesPerDay: number;
}
