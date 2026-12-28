/**
 * Rendered against the real `useDocAnalysis` / `useDocAnalysisEnabled` hooks and a real
 * QueryClient; only `fetch` is mocked, at the API-route level, with replies shaped like the
 * backend's `DocAnalysisUI`.
 */

import { clearMockUrlParamsInitial, useMockUrlParams as mockUseUrlParams, setMockUrlParamsInitial } from "@/test-utils/mock-url-params";
import { focusManager, onlineManager, QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { DOC_ANALYSIS_STALL_MS, MAX_SUMMARY_POLL_FAILURES } from "../../../lib/hooks";
import type { DocAnalysisData, DocAnalysisRun } from "../../../lib/types/documentation-analysis";
import { presetWindow } from "../../../lib/utils/summary-window";
import DocumentationAnalysisPage, { DOC_ANALYSIS_NOT_ENABLED } from "../documentation-analysis";

jest.mock("next-auth/react", () => ({
  getCsrfToken: jest.fn(() => Promise.resolve("mock-csrf-token")),
  signOut: jest.fn(() => Promise.resolve()),
}));

jest.mock("../../../lib/hooks/useUrlParams", () => ({
  ...jest.requireActual("../../../lib/hooks/useUrlParams"),
  useUrlParams: mockUseUrlParams,
}));

jest.mock("../../tickets/EditTicketModal", () => ({
  __esModule: true,
  default: ({ ticketId, open }: { ticketId: string | null; open: boolean }) =>
    open ? <div data-testid="edit-ticket-modal">Ticket modal for {ticketId}</div> : null,
}));

const COMMIT_A = "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678";
const COMMIT_B = "b2c3d4e5f60718293a4b5c6d7e8f901234567890";

const window = { from: "2026-03-10", to: "2026-03-23" };

const example: DocAnalysisData = {
  ...window,
  contextMode: "whole",
  counts: { total: 8, correct: 1, missing: 2, incorrect: 1, notApplicable: 1, unclassified: 3, failed: 1, undetermined: 0, docsChanged: 1 },
  areas: [
    { area: "access", total: 2, correct: 1, missing: 0, incorrect: 1, notApplicable: 0 },
    { area: "builds", total: 1, correct: 0, missing: 1, incorrect: 0, notApplicable: 0 },
    { total: 2, correct: 0, missing: 1, incorrect: 0, notApplicable: 1 },
  ],
  citedPages: [{ page: "guides/keys.md", count: 2, correct: 1, incorrect: 1, ticketIds: ["1", "3"] }],
  missingByArea: [
    { area: "builds", count: 1, ticketIds: ["4"] },
    { count: 1, ticketIds: ["2"] },
  ],
  gaps: [
    { kind: "missing", page: "guides/builds.md", count: 1, ticketIds: ["4"] },
    { kind: "incorrect", page: "guides/keys.md", count: 1, ticketIds: ["1"] },
    { kind: "missing", count: 1, ticketIds: ["2"] },
  ],
  results: [
    {
      ticketId: "1",
      channelId: "C123",
      queryTs: "1710000001.000100",
      raisedAt: "2026-03-11T10:00:00Z",
      classification: "incorrect",
      question: "How do I rotate a deploy key?",
      answerSummary: "Support said only the platform team can rotate keys.",
      tags: ["deploy-key"],
      docPaths: ["guides/keys.md"],
      evidenceQuote: "To rotate a key, run the rotate command.",
      rationale: "The page says tenants rotate keys; support said they cannot.",
      area: "access",
      areas: ["access"],
      docsVersion: COMMIT_A,
      docsChanged: true,
      analysedAt: "2026-03-24T08:00:00Z",
    },
    {
      ticketId: "4",
      channelId: "C123",
      queryTs: "1710000004.000100",
      raisedAt: "2026-03-14T10:00:00Z",
      classification: "missing",
      question: "How do I cache build layers?",
      tags: [],
      docPaths: ["guides/builds.md"],
      gapPage: "guides/builds.md",
      gapTitle: "Caching build layers",
      rationale: "No page covers layer caching.",
      area: "builds",
      areas: ["builds"],
      docsVersion: COMMIT_B,
      docsChanged: false,
      analysedAt: "2026-03-25T08:00:00Z",
    },
    {
      ticketId: "2",
      channelId: "C123",
      queryTs: "1710000002.000100",
      raisedAt: "2026-03-12T10:00:00Z",
      classification: "missing",
      question: "Can I pin a runtime version?",
      tags: [],
      docPaths: [],
      rationale: "Nothing in the documentation covers runtime pinning.",
      areas: [],
      docsVersion: COMMIT_B,
      docsChanged: false,
      analysedAt: "2026-03-25T08:00:00Z",
    },
    {
      ticketId: "3",
      channelId: "C123",
      queryTs: "1710000003.000100",
      raisedAt: "2026-03-13T10:00:00Z",
      classification: "correct",
      question: "Where do I find my deploy keys?",
      tags: [],
      docPaths: ["guides/keys.md"],
      evidenceQuote: "Keys are listed under Settings.",
      rationale: "The page answers it.",
      area: "access",
      areas: ["access"],
      docsVersion: COMMIT_B,
      docsChanged: false,
      analysedAt: "2026-03-25T08:00:00Z",
    },
    {
      ticketId: "5",
      channelId: "C123",
      queryTs: "1710000005.000100",
      raisedAt: "2026-03-15T10:00:00Z",
      classification: "not_applicable",
      question: "Please add a new region.",
      tags: [],
      docPaths: [],
      rationale: "A request for a change, not a documentation question.",
      areas: [],
      docsVersion: COMMIT_B,
      docsChanged: false,
      analysedAt: "2026-03-25T08:00:00Z",
    },
  ],
  run: { state: "idle" },
  documentation: { version: COMMIT_B, refreshedAt: "2026-03-26T06:00:00Z" },
};

const withRun = (run: DocAnalysisRun, data: DocAnalysisData = example): DocAnalysisData => ({ ...data, run });

// ===== fetch mocking at the API-route level =====

type MockReply = { status: number; body?: unknown } | Promise<never>;
type RouteHandler = (url: string) => MockReply;

const originalFetch = global.fetch;
const pending: RouteHandler = () => new Promise<never>(() => {});
const flag =
  (enabled: boolean): RouteHandler =>
  () => ({ status: 200, body: { enabled } });

const PROMPTS_URL = "/api/documentation-analysis/prompts";

function mockApi(analysisReply: RouteHandler, enabledReply: RouteHandler = flag(true)) {
  global.fetch = jest.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    let reply: MockReply;
    if (url === "/api/documentation-analysis/enabled") reply = enabledReply(url);
    else if (url.startsWith("/api/documentation-analysis?")) reply = analysisReply(url);
    else if (url === PROMPTS_URL)
      reply = {
        status: 200,
        body: {
          prompts: [{ key: "documentation_classification", version: 4, content: "Classify the thread." }],
          maxCharacters: 20000,
          maxSavesPerDay: 5,
        },
      };
    else if (url === `${PROMPTS_URL}/documentation_classification` && init?.method === "PUT")
      reply = { status: 200, body: { key: "documentation_classification", version: 5, content: JSON.parse(String(init.body)).content } };
    else throw new Error(`Unexpected fetch: ${url}`);
    const { status, body } = await reply;
    return { ok: status >= 200 && status < 300, status, json: async () => body } as Response;
  }) as jest.MockedFunction<typeof fetch>;
}

/** Like the backend, echoes the requested window. */
const ok =
  (body: DocAnalysisData): RouteHandler =>
  (url) => {
    const requested = new URLSearchParams(url.split("?")[1]);
    return { status: 200, body: { ...body, from: requested.get("from"), to: requested.get("to") } };
  };

function sequence(...replies: (DocAnalysisData | RouteHandler)[]): RouteHandler {
  let index = 0;
  return (url) => {
    const reply = replies[Math.min(index++, replies.length - 1)];
    return typeof reply === "function" ? reply(url) : ok(reply)(url);
  };
}

const analysisRequests = () =>
  (global.fetch as jest.MockedFunction<typeof fetch>).mock.calls
    .map(([input]) => String(input))
    .filter((url) => url.startsWith("/api/documentation-analysis?"));

function renderPage() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <DocumentationAnalysisPage />
    </QueryClientProvider>
  );
}

const findBody = () => screen.findByTestId("doc-analysis-body");
const results = () => screen.getAllByTestId("doc-analysis-result");
const ticketNumbers = () => results().map((row) => within(row).getByText(/^#\d+$/).textContent);

async function openDetails(row: HTMLElement) {
  fireEvent.click(row);
  return screen.findByTestId("doc-analysis-result-details");
}

async function closeDetails() {
  fireEvent.click(within(screen.getByTestId("doc-analysis-result-details")).getByRole("button", { name: "Close" }));
  await waitFor(() => expect(screen.queryByTestId("doc-analysis-result-details")).not.toBeInTheDocument());
}

async function pickFilter(user: ReturnType<typeof userEvent.setup>, title: RegExp, option: string) {
  await user.click(within(screen.getByTestId("doc-analysis-filters")).getByRole("button", { name: title }));
  await user.click(await screen.findByRole("option", { name: option }));
}

/** More tickets than one page of the table holds, all missing, numbered from 101. */
function manyResults(count: number): DocAnalysisData {
  return {
    ...example,
    results: Array.from({ length: count }, (_, index) => ({
      ...example.results[1],
      ticketId: String(101 + index),
      queryTs: `1710000${101 + index}.000100`,
    })),
  };
}

describe("DocumentationAnalysisPage", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    clearMockUrlParamsInitial();
    mockApi(ok(example));
  });

  afterEach(() => {
    jest.useRealTimers();
    global.fetch = originalFetch;
  });

  describe("feature flag and window", () => {
    it("says the page is off and asks for nothing when the feature is disabled", async () => {
      mockApi(ok(example), flag(false));

      renderPage();

      const block = await screen.findByTestId("doc-analysis-not-enabled");
      expect(within(block).getByText(DOC_ANALYSIS_NOT_ENABLED.title)).toBeInTheDocument();
      expect(screen.queryByTestId("doc-analysis-date-filter")).not.toBeInTheDocument();
      expect(screen.queryByTestId("doc-analysis-prompts")).not.toBeInTheDocument();
      expect(analysisRequests()).toHaveLength(0);
    });

    it("holds the request while the flag is checked", async () => {
      mockApi(ok(example), pending);

      renderPage();

      expect(screen.getByText("Loading documentation analysis...")).toBeInTheDocument();
      await act(async () => {});
      expect(analysisRequests()).toHaveLength(0);
    });

    it("asks for the analysis anyway when the flag check fails", async () => {
      mockApi(ok(example), () => ({ status: 500, body: {} }));

      renderPage();

      await findBody();
      expect(analysisRequests()).toHaveLength(1);
    });

    it("says the page is off when the backend has no such endpoint", async () => {
      mockApi(() => ({ status: 404, body: { error: "Backend error: 404" } }));

      renderPage();

      const block = await screen.findByTestId("doc-analysis-error");
      expect(within(block).getByText(DOC_ANALYSIS_NOT_ENABLED.title)).toBeInTheDocument();
    });

    it("dims the last window's results while the selected one loads", async () => {
      mockApi(sequence(example, pending));
      renderPage();
      const body = await findBody();
      expect(body).toHaveAttribute("aria-busy", "false");

      fireEvent.click(screen.getByTestId("doc-analysis-date-filter"));
      fireEvent.click(await screen.findByRole("option", { name: "Last Week" }));

      expect(await screen.findByText("Loading the selected window...")).toBeInTheDocument();
      expect(body).toHaveAttribute("aria-busy", "true");
      expect(results()).toHaveLength(5);
    });

    it("opens on the Support Summary's default window and sends the CSRF token, as the request starts work", async () => {
      renderPage();

      await findBody();
      const { from, to } = presetWindow("last2Weeks");
      expect(analysisRequests()).toEqual([`/api/documentation-analysis?from=${from}&to=${to}`]);
      const [, init] = (global.fetch as jest.Mock).mock.calls.find(([url]) => String(url).startsWith("/api/documentation-analysis?"));
      expect(init.headers).toEqual({ "X-CSRF-Token": "mock-csrf-token" });
      expect(screen.getByTestId("doc-analysis-window")).toHaveTextContent("Last 2 weeks");
      expect(screen.getByTestId("doc-analysis-window")).toHaveTextContent("8 closed tickets");
    });

    it("asks for nothing while a custom range is edited, and asks once it is applied", async () => {
      renderPage();
      await findBody();
      const { from, to } = presetWindow("last2Weeks");

      fireEvent.click(screen.getByTestId("doc-analysis-date-filter"));
      fireEvent.click(await screen.findByRole("option", { name: "Custom" }));
      expect(screen.getByLabelText("From date")).toHaveValue(from);
      expect(screen.getByLabelText("To date")).toHaveValue(to);
      const apply = screen.getByRole("button", { name: "Apply" });
      expect(apply).toBeDisabled();

      fireEvent.change(screen.getByLabelText("From date"), { target: { value: "2026-02-02" } });
      fireEvent.change(screen.getByLabelText("To date"), { target: { value: "" } });
      expect(apply).toBeDisabled();
      fireEvent.change(screen.getByLabelText("To date"), { target: { value: "2026-02-10" } });
      fireEvent.change(screen.getByLabelText("To date"), { target: { value: "2026-02-20" } });
      await act(async () => {});
      expect(analysisRequests()).toEqual([`/api/documentation-analysis?from=${from}&to=${to}`]);
      expect(screen.getByTestId("doc-analysis-window")).toHaveTextContent("Last 2 weeks");

      fireEvent.click(apply);

      await waitFor(() => expect(screen.getByTestId("doc-analysis-window")).toHaveTextContent("2 – 20 Feb 2026"));
      expect(analysisRequests()).toEqual([
        `/api/documentation-analysis?from=${from}&to=${to}`,
        "/api/documentation-analysis?from=2026-02-02&to=2026-02-20",
      ]);
      expect(screen.getByRole("button", { name: "Apply" })).toBeDisabled();
    });

    it("applies a custom range with Enter, and refuses an inverted one", async () => {
      renderPage();
      await findBody();

      fireEvent.click(screen.getByTestId("doc-analysis-date-filter"));
      fireEvent.click(await screen.findByRole("option", { name: "Custom" }));
      fireEvent.change(screen.getByLabelText("From date"), { target: { value: "2026-02-20" } });
      fireEvent.change(screen.getByLabelText("To date"), { target: { value: "2026-02-02" } });
      expect(screen.getByRole("alert")).toHaveTextContent("Invalid range: end date is before start date");
      expect(screen.getByRole("button", { name: "Apply" })).toBeDisabled();
      fireEvent.submit(screen.getByLabelText("To date"));
      await act(async () => {});
      expect(analysisRequests()).toHaveLength(1);

      fireEvent.change(screen.getByLabelText("To date"), { target: { value: "2026-02-27" } });
      fireEvent.submit(screen.getByLabelText("To date"));

      await waitFor(() => expect(analysisRequests()).toContain("/api/documentation-analysis?from=2026-02-20&to=2026-02-27"));
    });

    it("asks for nothing while a link's custom range is incomplete, and says to choose one", async () => {
      setMockUrlParamsInitial({ dateFilter: "custom", dateFrom: "2026-02-02" });

      renderPage();

      expect(await screen.findByTestId("doc-analysis-choose-range")).toHaveTextContent("Choose the dates of the custom range");
      await act(async () => {});
      expect(analysisRequests()).toHaveLength(0);
      expect(screen.queryByTestId("doc-analysis-body")).not.toBeInTheDocument();
    });

    it("loads a link's complete custom range at once", async () => {
      setMockUrlParamsInitial({ dateFilter: "custom", dateFrom: "2026-02-02", dateTo: "2026-02-20" });

      renderPage();

      await findBody();
      expect(analysisRequests()).toEqual(["/api/documentation-analysis?from=2026-02-02&to=2026-02-20"]);
    });

    it("caps a custom range at today (UTC) and asks for nothing that ends later", async () => {
      jest.useFakeTimers({ now: new Date("2026-03-25T23:30:00Z"), doNotFake: ["setTimeout", "setInterval", "queueMicrotask"] });
      renderPage();
      await findBody();

      fireEvent.click(screen.getByTestId("doc-analysis-date-filter"));
      fireEvent.click(await screen.findByRole("option", { name: "Custom" }));
      expect(screen.getByLabelText("From date")).toHaveAttribute("max", "2026-03-25");
      expect(screen.getByLabelText("To date")).toHaveAttribute("max", "2026-03-25");
      fireEvent.change(screen.getByLabelText("From date"), { target: { value: "2026-03-20" } });
      fireEvent.change(screen.getByLabelText("To date"), { target: { value: "2026-03-26" } });

      expect(screen.getByRole("alert")).toHaveTextContent("Invalid range: end date is after today");
      expect(screen.getByRole("button", { name: "Apply" })).toBeDisabled();

      fireEvent.change(screen.getByLabelText("To date"), { target: { value: "2026-03-25" } });
      fireEvent.click(screen.getByRole("button", { name: "Apply" }));
      await waitFor(() => expect(analysisRequests()).toContain("/api/documentation-analysis?from=2026-03-20&to=2026-03-25"));
      expect(analysisRequests()).not.toContain("/api/documentation-analysis?from=2026-03-20&to=2026-03-26");
    });

    it("shows the backend's explanation of an invalid window", async () => {
      mockApi(() => ({
        status: 400,
        body: {
          error: "Backend error: 400",
          code: "DOCUMENTATION_ANALYSIS_WINDOW_INVALID",
          detail: "The window must not exceed 92 days (about one quarter)",
        },
      }));

      renderPage();

      const block = await screen.findByTestId("doc-analysis-error");
      expect(within(block).getByText("The selected range is invalid")).toBeInTheDocument();
      expect(within(block).getByText("The window must not exceed 92 days (about one quarter)")).toBeInTheDocument();
    });

    it("explains a refusal for lack of access", async () => {
      mockApi(() => ({ status: 403, body: { error: "Backend error: 403" } }));

      renderPage();

      const block = await screen.findByTestId("doc-analysis-error");
      expect(within(block).getByText("You do not have permission to view the Documentation Analysis")).toBeInTheDocument();
    });
  });

  describe("results", () => {
    it("shows the count of each classification, the tickets not yet classified and those that failed", async () => {
      renderPage();
      await findBody();

      expect(screen.getByTestId("doc-analysis-count-incorrect")).toHaveTextContent("Conflicts with support's answer1");
      expect(screen.getByTestId("doc-analysis-count-missing")).toHaveTextContent("Missing2");
      expect(screen.getByTestId("doc-analysis-count-correct")).toHaveTextContent("Correct1");
      expect(screen.getByTestId("doc-analysis-count-not-applicable")).toHaveTextContent("Not applicable1");
      const unclassified = screen.getByTestId("doc-analysis-count-unclassified");
      expect(unclassified).toHaveTextContent("Not yet classified3");
      expect(unclassified).toHaveTextContent("1 of them failed to classify");
    });

    it("counts per area, with the tickets that have none last as No area", async () => {
      renderPage();
      await findBody();

      const rows = within(screen.getByTestId("doc-analysis-product-areas")).getAllByRole("row").slice(1);
      expect(rows.map((row) => row.textContent)).toEqual(["access10102", "builds01001", "No area01012"]);
    });

    it("groups missing tickets by area and cited pages with their split", async () => {
      renderPage();
      await findBody();

      const missing = screen.getByTestId("doc-analysis-missing-by-area");
      expect(within(missing).getByText("builds")).toBeInTheDocument();
      expect(within(missing).getByText("No area")).toBeInTheDocument();

      const pages = screen.getByTestId("doc-analysis-cited-pages");
      expect(within(pages).getByText("guides/keys.md")).toBeInTheDocument();
      expect(pages).toHaveTextContent("1 conflicting · 1 correct");

      fireEvent.click(within(pages).getByText("guides/keys.md"));
      expect(within(pages).getByRole("button", { name: "View ticket 1" })).toBeInTheDocument();
      expect(within(pages).getByRole("button", { name: "View ticket 3" })).toBeInTheDocument();
    });

    it("lists the tickets in the order the API gives, with conflicts labelled as such", async () => {
      renderPage();
      await findBody();

      expect(ticketNumbers()).toEqual(["#1", "#4", "#2", "#3", "#5"]);
      expect(within(results()[0]).getByText("Conflicts with support's answer")).toBeInTheDocument();
      expect(screen.queryByText(/incorrect/i)).not.toBeInTheDocument();
    });

    it("shows each ticket's question, area, tags, page and when it was raised in its row", async () => {
      renderPage();
      await findBody();

      const conflict = results()[0];
      expect(within(conflict).getByText("How do I rotate a deploy key?")).toBeInTheDocument();
      expect(within(conflict).getByText("access")).toBeInTheDocument();
      expect(within(conflict).getByText("deploy-key")).toBeInTheDocument();
      expect(within(conflict).getByText("guides/keys.md")).toBeInTheDocument();
      expect(within(conflict).getByText("11 Mar 2026, 10:00")).toBeInTheDocument();
      expect(within(conflict).queryByText("The documentation says")).not.toBeInTheDocument();
      expect(within(results()[2]).getByText("No area")).toBeInTheDocument();
      expect(screen.queryByTestId("doc-analysis-result-details")).not.toBeInTheDocument();
    });

    it("opens a conflict's quoted passage beside support's answer, with its page, rationale and tags, from its row", async () => {
      renderPage();
      await findBody();

      const conflict = await openDetails(results()[0]);
      expect(within(conflict).getByText("#1")).toBeInTheDocument();
      expect(within(conflict).getByText("Conflicts with support's answer")).toBeInTheDocument();
      expect(within(conflict).getByText("Raised 11 Mar 2026, 10:00 UTC")).toBeInTheDocument();
      expect(within(conflict).getByText("How do I rotate a deploy key?")).toBeInTheDocument();
      expect(within(conflict).getByText("The documentation says")).toBeInTheDocument();
      expect(within(conflict).getByText("To rotate a key, run the rotate command.")).toBeInTheDocument();
      expect(within(conflict).getByText("Support answered")).toBeInTheDocument();
      expect(within(conflict).getByText("Support said only the platform team can rotate keys.")).toBeInTheDocument();
      expect(within(conflict).getByText("Cited page")).toBeInTheDocument();
      expect(within(conflict).getByText("guides/keys.md")).toBeInTheDocument();
      expect(within(conflict).getByText("The page says tenants rotate keys; support said they cannot.")).toBeInTheDocument();
      expect(within(conflict).getByText("deploy-key")).toBeInTheDocument();
      expect(within(conflict).getByText("access")).toBeInTheDocument();
    });

    it("opens the details of a focused row with Enter or Space, and closes them", async () => {
      const user = userEvent.setup();
      renderPage();
      await findBody();

      for (const key of ["{Enter}", " "]) {
        const row = results()[1];
        row.focus();
        expect(row).toHaveFocus();
        expect(row).toHaveAccessibleName("Show the evidence for ticket 4");

        await user.keyboard(key);
        expect(within(await screen.findByTestId("doc-analysis-result-details")).getByText("#4")).toBeInTheDocument();

        await closeDetails();
      }
      expect(results()).toHaveLength(5);
    });

    it("does not open the details again when a ticket's result goes away and comes back", async () => {
      jest.useFakeTimers();
      const running = (done: number): DocAnalysisRun => ({ state: "running", progress: { ...window, done, total: 4 } });
      mockApi(sequence(withRun(running(1)), withRun(running(2), { ...example, results: example.results.slice(1) }), example));
      renderPage();
      await findBody();
      await openDetails(results()[0]);

      await act(async () => {
        jest.advanceTimersByTime(3000);
      });
      await waitFor(() => expect(screen.queryByTestId("doc-analysis-result-details")).not.toBeInTheDocument());

      await act(async () => {
        jest.advanceTimersByTime(3000);
      });
      await waitFor(() => expect(results()).toHaveLength(5));
      expect(screen.queryByTestId("doc-analysis-result-details")).not.toBeInTheDocument();
    });

    it("with routed, calls the tickets no area was picked for No area picked and says what that means", async () => {
      mockApi(ok({ ...example, contextMode: "routed" }));
      renderPage();
      await findBody();

      const rows = within(screen.getByTestId("doc-analysis-product-areas")).getAllByRole("row").slice(1);
      expect(rows.map((row) => row.textContent)).toEqual(["access10102", "builds01001", "No area picked01012"]);
      const missing = screen.getByTestId("doc-analysis-missing-by-area");
      expect(within(missing).getByText("No area picked")).toBeInTheDocument();
      expect(missing).toHaveTextContent("Judged from the page index and the pages outside any area: no area's pages were read");
      expect(within(results()[2]).getByText("No area picked")).toBeInTheDocument();
      expect(screen.queryByText("No area")).not.toBeInTheDocument();

      const details = await openDetails(results()[2]);
      expect(within(details).getByText("No area picked")).toBeInTheDocument();
    });

    it("says how many failed tickets were left undetermined", async () => {
      mockApi(ok({ ...example, counts: { ...example.counts, unclassified: 3, failed: 3, undetermined: 2 } }));
      renderPage();
      await findBody();

      expect(screen.getByTestId("doc-analysis-count-unclassified")).toHaveTextContent("3 of them failed to classify, 2 undetermined");
    });

    it("with routed, says that undetermined tickets are those whose areas picked missed the answer", async () => {
      mockApi(ok({ ...example, contextMode: "routed", counts: { ...example.counts, unclassified: 3, failed: 3, undetermined: 2 } }));
      renderPage();
      await findBody();

      expect(screen.getByTestId("doc-analysis-count-unclassified")).toHaveTextContent(
        "3 of them failed to classify, 2 because the areas picked did not hold the answer"
      );
    });

    it("leaves out the undetermined count when there is none", async () => {
      renderPage();
      await findBody();

      expect(screen.queryByTestId("doc-analysis-count-undetermined")).not.toBeInTheDocument();
    });

    it("shows a missing ticket's closest page, and No area when it has none", async () => {
      renderPage();
      await findBody();

      const withPage = await openDetails(results()[1]);
      const closest = within(withPage).getByText("Closest page").parentElement!;
      expect(within(closest).getByText("guides/builds.md")).toBeInTheDocument();
      await closeDetails();

      const withoutPage = await openDetails(results()[2]);
      expect(within(withoutPage).getByText("No area")).toBeInTheDocument();
      expect(within(withoutPage).queryByText(/Closest/)).not.toBeInTheDocument();
    });

    it("leaves out the question line of a ticket that asked nothing", async () => {
      const asksNothing = { ...example.results[4], question: "" };
      mockApi(ok({ ...example, results: [example.results[0], asksNothing] }));

      renderPage();
      await findBody();

      expect(within(await openDetails(results()[0])).getByTestId("doc-analysis-question")).toHaveTextContent(
        "How do I rotate a deploy key?"
      );
      await closeDetails();
      expect(within(await openDetails(results()[1])).queryByTestId("doc-analysis-question")).not.toBeInTheDocument();
    });

    it("shows each result's documentation version, shortened, and marks one that is not the current version", async () => {
      renderPage();
      await findBody();

      expect(within(await openDetails(results()[0])).getByTestId("doc-analysis-result-version")).toHaveTextContent(
        "Made against documentation a1b2c3d (not the current version, so this result may be out of date)"
      );
      await closeDetails();
      const current = within(await openDetails(results()[1])).getByTestId("doc-analysis-result-version");
      expect(current).toHaveTextContent("Made against documentation b2c3d4e");
      expect(current).not.toHaveTextContent("not the current version");
    });

    it("shows the documentation's current version and last refresh", async () => {
      renderPage();
      await findBody();

      expect(screen.getByTestId("doc-analysis-documentation")).toHaveTextContent(
        "Documentation version b2c3d4e, last refreshed 26 Mar 2026, 06:00 UTC"
      );
    });

    it("says so when the documentation has not been fetched yet", async () => {
      mockApi(ok({ ...example, documentation: undefined }));

      renderPage();
      await findBody();

      expect(screen.getByTestId("doc-analysis-documentation")).toHaveTextContent("The documentation has not been fetched yet.");
    });

    it("counts and marks the results made against an earlier version of the documentation, as the API flags them", async () => {
      renderPage();
      await findBody();

      expect(screen.getByTestId("doc-analysis-docs-changed")).toHaveTextContent(
        "1 result was made against an earlier version of the documentation and may be out of date"
      );
      expect(within(results()[0]).getByText("Older docs")).toBeInTheDocument();
      for (const row of results().slice(1)) expect(within(row).queryByText("Older docs")).not.toBeInTheDocument();
    });

    it("says nothing of older documentation when no result was made against it", async () => {
      mockApi(
        ok({
          ...example,
          counts: { ...example.counts, docsChanged: 0 },
          results: example.results.map((result) => ({ ...result, docsChanged: false })),
        })
      );

      renderPage();
      await findBody();

      expect(screen.queryByTestId("doc-analysis-docs-changed")).not.toBeInTheDocument();
      expect(screen.queryByText("Older docs")).not.toBeInTheDocument();
      expect(within(await openDetails(results()[0])).getByTestId("doc-analysis-result-version")).not.toHaveTextContent(
        "not the current version"
      );
    });

    it("shows a classification it does not know as the API sends it", async () => {
      const unknown = { ...example.results[3], classification: "partly_correct" } as unknown as DocAnalysisData["results"][number];
      mockApi(ok({ ...example, results: [unknown] }));

      renderPage();
      await findBody();

      expect(within(results()[0]).getByText("partly_correct")).toBeInTheDocument();
    });

    it("links each ticket to its Slack thread and opens the ticket in place of the details", async () => {
      renderPage();
      await findBody();

      const details = await openDetails(results()[0]);
      expect(within(details).getByRole("link", { name: "Open ticket 1 in Slack" })).toHaveAttribute(
        "href",
        "https://slack.com/archives/C123/p1710000001000100"
      );
      fireEvent.click(within(details).getByRole("button", { name: "View ticket" }));

      expect(screen.getByTestId("edit-ticket-modal")).toHaveTextContent("Ticket modal for 1");
      await waitFor(() => expect(screen.queryByTestId("doc-analysis-result-details")).not.toBeInTheDocument());
    });

    it("filters the table by classification, area and tag in the browser", async () => {
      const user = userEvent.setup();
      renderPage();
      await findBody();
      expect(screen.getByTestId("doc-analysis-results-count")).toHaveTextContent("5 classified");

      await pickFilter(user, /Classification/, "Missing");
      await waitFor(() => expect(ticketNumbers()).toEqual(["#4", "#2"]));
      expect(screen.getByTestId("doc-analysis-results-count")).toHaveTextContent("2 of 5 classified");

      await pickFilter(user, /^Area/, "No area");
      await waitFor(() => expect(ticketNumbers()).toEqual(["#2"]));

      await pickFilter(user, /Tag/, "deploy-key");
      expect(await screen.findByText("No ticket matches these filters.")).toBeInTheDocument();
      expect(screen.queryByTestId("doc-analysis-result")).not.toBeInTheDocument();
      expect(analysisRequests()).toHaveLength(1);
    });

    it("filters by the area a ticket is counted under and by tag", async () => {
      const user = userEvent.setup();
      renderPage();
      await findBody();

      await pickFilter(user, /^Area/, "access");
      await waitFor(() => expect(ticketNumbers()).toEqual(["#1", "#3"]));

      await pickFilter(user, /Tag/, "deploy-key");
      await waitFor(() => expect(ticketNumbers()).toEqual(["#1"]));
    });

    it("applies the filters a link carries", async () => {
      setMockUrlParamsInitial({ classification: "missing", area: "builds" });

      renderPage();
      await findBody();

      expect(ticketNumbers()).toEqual(["#4"]);
    });

    it("keeps a filter from a link selected when no ticket matches it yet", async () => {
      setMockUrlParamsInitial({ area: "an-area-of-another-window" });

      renderPage();
      await findBody();

      expect(screen.getByText("No ticket matches these filters.")).toBeInTheDocument();
      expect(screen.getByTestId("doc-analysis-results-count")).toHaveTextContent("0 of 5 classified");
      expect(within(screen.getByTestId("doc-analysis-filters")).getByRole("button", { name: /^Area/ })).toHaveTextContent(
        "an-area-of-another-window"
      );
    });

    it("stays on the last page a link's page is cut back to while a run saves more results", async () => {
      jest.useFakeTimers();
      setMockUrlParamsInitial({ page: "7" });
      const running: DocAnalysisRun = { state: "running", progress: { ...window, done: 20, total: 50 } };
      mockApi(sequence(withRun(running, manyResults(20)), manyResults(50)));
      renderPage();
      await findBody();
      const card = screen.getByTestId("doc-analysis-results");
      expect(within(card).getByText("Page 2 of 2")).toBeInTheDocument();

      await act(async () => {
        jest.advanceTimersByTime(3000);
      });

      await waitFor(() => expect(within(card).getByText("Page 2 of 4")).toBeInTheDocument());
    });

    it("shows 15 tickets a page and moves between pages", async () => {
      mockApi(ok(manyResults(32)));
      renderPage();
      await findBody();

      const card = screen.getByTestId("doc-analysis-results");
      expect(results()).toHaveLength(15);
      expect(ticketNumbers()[0]).toBe("#101");
      expect(within(card).getByText("Page 1 of 3")).toBeInTheDocument();
      expect(within(card).getByRole("button", { name: "Previous" })).toBeDisabled();

      fireEvent.click(within(card).getByRole("button", { name: "Next" }));
      expect(ticketNumbers()[0]).toBe("#116");
      fireEvent.click(within(card).getByRole("button", { name: "Next" }));

      expect(ticketNumbers()).toEqual(["#131", "#132"]);
      expect(within(card).getByText("Page 3 of 3")).toBeInTheDocument();
      expect(within(card).getByRole("button", { name: "Next" })).toBeDisabled();

      fireEvent.click(within(card).getByRole("button", { name: "Previous" }));
      expect(ticketNumbers()[0]).toBe("#116");
    });

    it("goes back to the first page when the window changes", async () => {
      mockApi(ok(manyResults(32)));
      renderPage();
      await findBody();
      const card = screen.getByTestId("doc-analysis-results");
      fireEvent.click(within(card).getByRole("button", { name: "Next" }));
      expect(within(card).getByText("Page 2 of 3")).toBeInTheDocument();

      fireEvent.click(screen.getByTestId("doc-analysis-date-filter"));
      fireEvent.click(await screen.findByRole("option", { name: "Last Week" }));

      await waitFor(() => expect(analysisRequests()).toHaveLength(2));
      await waitFor(() => expect(within(card).getByText("Page 1 of 3")).toBeInTheDocument());
    });

    it("goes back to the first page when a filter changes, and shows no page controls for one page", async () => {
      const user = userEvent.setup();
      mockApi(ok({ ...manyResults(20), results: [...manyResults(20).results, example.results[0]] }));
      renderPage();
      await findBody();
      const card = screen.getByTestId("doc-analysis-results");
      fireEvent.click(within(card).getByRole("button", { name: "Next" }));
      expect(results()).toHaveLength(6);

      await pickFilter(user, /Classification/, "Conflicts with support's answer");

      await waitFor(() => expect(ticketNumbers()).toEqual(["#1"]));
      expect(within(card).queryByRole("button", { name: "Next" })).not.toBeInTheDocument();
    });

    it("says when no closed tickets were raised in the window", async () => {
      mockApi(
        ok({
          ...example,
          counts: {
            total: 0,
            correct: 0,
            missing: 0,
            incorrect: 0,
            notApplicable: 0,
            unclassified: 0,
            failed: 0,
            undetermined: 0,
            docsChanged: 0,
          },
          areas: [],
          citedPages: [],
          missingByArea: [],
          results: [],
        })
      );

      renderPage();
      await findBody();

      expect(screen.getByText("No closed tickets were raised in this window.")).toBeInTheDocument();
      expect(screen.queryByTestId("doc-analysis-results")).not.toBeInTheDocument();
    });

    it("says results appear as they are saved while nothing is classified yet", async () => {
      mockApi(
        ok(
          withRun(
            { state: "running", progress: { ...window, done: 0, total: 0 } },
            {
              ...example,
              counts: {
                total: 4,
                correct: 0,
                missing: 0,
                incorrect: 0,
                notApplicable: 0,
                unclassified: 4,
                failed: 0,
                undetermined: 0,
                docsChanged: 0,
              },
              areas: [],
              citedPages: [],
              missingByArea: [],
              gaps: [],
              results: [],
            }
          )
        )
      );

      renderPage();
      await findBody();

      expect(
        within(screen.getByTestId("doc-analysis-results")).getByText(
          "No ticket has been classified yet. Results appear here as they are saved."
        )
      ).toBeInTheDocument();
      expect(screen.getByText("No ticket in this window is missing documentation.")).toBeInTheDocument();
      expect(screen.getByText("No result cites a page yet.")).toBeInTheDocument();
    });
  });

  describe("gaps", () => {
    const gapRows = () => screen.getAllByTestId("doc-analysis-gap-row");

    async function openGaps(user: ReturnType<typeof userEvent.setup>) {
      await user.click(screen.getByRole("tab", { name: /Gaps/ }));
      return screen.findByTestId("doc-analysis-gaps");
    }

    it("opens on the tickets, with the number of tickets and gaps on the tabs", async () => {
      renderPage();
      await findBody();

      expect(screen.getByRole("tab", { name: /Tickets/ })).toHaveAttribute("aria-selected", "true");
      expect(screen.getByRole("tab", { name: /Tickets/ })).toHaveTextContent("Tickets5");
      expect(screen.getByRole("tab", { name: /Gaps/ })).toHaveTextContent("Gaps3");
      expect(screen.getByTestId("doc-analysis-results")).toBeInTheDocument();
      expect(screen.queryByTestId("doc-analysis-gaps")).not.toBeInTheDocument();
    });

    it("lists the gaps in the order the API gives, each with its page, type, tickets and latest ticket", async () => {
      const user = userEvent.setup();
      renderPage();
      await findBody();

      const gaps = await openGaps(user);

      expect(screen.queryByTestId("doc-analysis-results")).not.toBeInTheDocument();
      expect(within(gaps).getByTestId("doc-analysis-gaps-count")).toHaveTextContent("3 gaps from 3 tickets");
      expect(gapRows().map((row) => row.textContent)).toEqual([
        "guides/builds.mdMissing114 Mar 2026, 10:00",
        "guides/keys.mdConflicts with support's answer111 Mar 2026, 10:00",
        "A new page · No areaMissing112 Mar 2026, 10:00",
      ]);
    });

    it("opens the Gaps tab from a link", async () => {
      setMockUrlParamsInitial({ tab: "gaps" });

      renderPage();
      await findBody();

      expect(screen.getByRole("tab", { name: /Gaps/ })).toHaveAttribute("aria-selected", "true");
      expect(gapRows()).toHaveLength(3);
    });

    it("counts a gap's tickets and takes the newest as its latest", async () => {
      setMockUrlParamsInitial({ tab: "gaps" });
      const second = { ...example.results[1], ticketId: "6", raisedAt: "2026-03-20T09:30:00Z", gapTitle: undefined };
      mockApi(
        ok({
          ...example,
          gaps: [{ kind: "missing", page: "guides/builds.md", count: 2, ticketIds: ["4", "6"] }],
          results: [...example.results, second],
        })
      );

      renderPage();
      await findBody();

      expect(screen.getByTestId("doc-analysis-gaps-count")).toHaveTextContent("1 gap from 2 tickets");
      expect(gapRows()[0]).toHaveTextContent("guides/builds.mdMissing220 Mar 2026, 09:30");
    });

    it("opens a gap onto its tickets, with the heading and the question of each, and closes it", async () => {
      setMockUrlParamsInitial({ tab: "gaps" });
      renderPage();
      await findBody();

      expect(gapRows()[0]).toHaveAttribute("aria-expanded", "false");
      expect(gapRows()[0]).toHaveAccessibleName("Show the tickets of guides/builds.md, Missing");
      fireEvent.click(gapRows()[0]);

      expect(gapRows()[0]).toHaveAttribute("aria-expanded", "true");
      const tickets = screen.getByTestId("doc-analysis-gap-tickets");
      expect(within(tickets).getByText("#4")).toBeInTheDocument();
      expect(within(tickets).getByText("Caching build layers")).toBeInTheDocument();
      expect(within(tickets).getByText("How do I cache build layers?")).toBeInTheDocument();

      fireEvent.click(gapRows()[0]);
      expect(screen.queryByTestId("doc-analysis-gap-tickets")).not.toBeInTheDocument();
    });

    it("shows one gap's tickets at a time, and opens a focused gap with Enter or Space", async () => {
      const user = userEvent.setup();
      setMockUrlParamsInitial({ tab: "gaps" });
      renderPage();
      await findBody();

      gapRows()[1].focus();
      await user.keyboard("{Enter}");
      expect(within(screen.getByTestId("doc-analysis-gap-tickets")).getByText("#1")).toBeInTheDocument();

      gapRows()[2].focus();
      expect(gapRows()[2]).toHaveAccessibleName("Show the tickets of A new page · No area, Missing");
      await user.keyboard(" ");
      expect(screen.getAllByTestId("doc-analysis-gap-tickets")).toHaveLength(1);
      expect(within(screen.getByTestId("doc-analysis-gap-tickets")).getByText("#2")).toBeInTheDocument();
    });

    it("tells apart a page's conflicts and its missing answers, which are separate gaps", async () => {
      setMockUrlParamsInitial({ tab: "gaps" });
      mockApi(
        ok({
          ...example,
          gaps: [
            { kind: "incorrect", page: "guides/keys.md", count: 1, ticketIds: ["1"] },
            { kind: "missing", page: "guides/keys.md", count: 1, ticketIds: ["4"] },
          ],
        })
      );

      renderPage();
      await findBody();

      expect(gapRows().map((row) => row.getAttribute("aria-label"))).toEqual([
        "Show the tickets of guides/keys.md, Conflicts with support's answer",
        "Show the tickets of guides/keys.md, Missing",
      ]);
      fireEvent.click(gapRows()[1]);
      expect(gapRows()[0]).toHaveAttribute("aria-expanded", "false");
      expect(within(screen.getByTestId("doc-analysis-gap-tickets")).getByText("#4")).toBeInTheDocument();
    });

    it("marks a gap's tickets that were judged against older documentation", async () => {
      setMockUrlParamsInitial({ tab: "gaps" });
      renderPage();
      await findBody();

      fireEvent.click(gapRows()[1]);
      expect(within(screen.getByTestId("doc-analysis-gap-tickets")).getByText("Older docs")).toBeInTheDocument();

      fireEvent.click(gapRows()[0]);
      expect(within(screen.getByTestId("doc-analysis-gap-tickets")).queryByText("Older docs")).not.toBeInTheDocument();
    });

    it("goes back to the first page of gaps, with none open, when the window changes", async () => {
      setMockUrlParamsInitial({ tab: "gaps" });
      mockApi(
        ok({
          ...example,
          gaps: Array.from({ length: 16 }, (_, index) => ({
            kind: "missing" as const,
            page: `guides/page-${String(index + 1).padStart(2, "0")}.md`,
            count: 1,
            ticketIds: ["4"],
          })),
        })
      );
      renderPage();
      await findBody();

      const gaps = () => screen.getByTestId("doc-analysis-gaps");
      fireEvent.click(within(gaps()).getByRole("button", { name: "Next" }));
      fireEvent.click(gapRows()[0]);
      expect(within(gaps()).getByText("Page 2 of 2")).toBeInTheDocument();
      expect(screen.getByTestId("doc-analysis-gap-tickets")).toBeInTheDocument();

      fireEvent.click(screen.getByTestId("doc-analysis-date-filter"));
      fireEvent.click(await screen.findByRole("option", { name: "Last Week" }));

      await waitFor(() => expect(within(gaps()).getByText("Page 1 of 2")).toBeInTheDocument());
      expect(screen.queryByTestId("doc-analysis-gap-tickets")).not.toBeInTheDocument();
    });

    it("opens a ticket's evidence from its gap, and the ticket from there", async () => {
      setMockUrlParamsInitial({ tab: "gaps" });
      renderPage();
      await findBody();

      fireEvent.click(gapRows()[0]);
      fireEvent.click(screen.getByRole("button", { name: "Show the evidence for ticket 4" }));

      const details = await screen.findByTestId("doc-analysis-result-details");
      expect(within(details).getByText("No page covers layer caching.")).toBeInTheDocument();
      fireEvent.click(within(details).getByRole("button", { name: "View ticket" }));

      expect(screen.getByTestId("edit-ticket-modal")).toHaveTextContent("Ticket modal for 4");
      await waitFor(() => expect(screen.queryByTestId("doc-analysis-result-details")).not.toBeInTheDocument());
    });

    it("says in a missing ticket's details where the answer belongs, and a new page when no page is the place", async () => {
      renderPage();
      await findBody();

      const onAPage = await openDetails(results()[1]);
      expect(within(onAPage).getByText("Where the answer belongs")).toBeInTheDocument();
      expect(within(onAPage).getByTestId("doc-analysis-gap")).toHaveTextContent("guides/builds.md · Caching build layers");
      await closeDetails();

      const onANewPage = await openDetails(results()[2]);
      expect(within(onANewPage).getByTestId("doc-analysis-gap")).toHaveTextContent(/^A new page$/);
      await closeDetails();

      const conflict = await openDetails(results()[0]);
      expect(within(conflict).queryByText("Where the answer belongs")).not.toBeInTheDocument();
    });

    it("names the area of the tickets that need a new page, and with routed calls none No area picked", async () => {
      setMockUrlParamsInitial({ tab: "gaps" });
      mockApi(
        ok({
          ...example,
          contextMode: "routed",
          gaps: [
            { kind: "missing", area: "builds", count: 1, ticketIds: ["4"] },
            { kind: "missing", count: 1, ticketIds: ["2"] },
          ],
        })
      );

      renderPage();
      await findBody();

      expect(gapRows()[0]).toHaveTextContent("A new page · builds");
      expect(gapRows()[1]).toHaveTextContent("A new page · No area picked");
    });

    it("says when the window has no gaps, and that they appear as tickets are classified while a run is active", async () => {
      setMockUrlParamsInitial({ tab: "gaps" });
      const results = example.results.filter(({ classification }) => classification === "correct" || classification === "not_applicable");
      const counts = { ...example.counts, total: 2, missing: 0, incorrect: 0, unclassified: 0, failed: 0, docsChanged: 0 };
      const noGaps = { ...example, counts, gaps: [], results };
      mockApi(sequence(withRun({ state: "running", progress: { ...window, done: 1, total: 2 } }, noGaps), noGaps));
      jest.useFakeTimers();

      renderPage();
      await findBody();

      const gaps = screen.getByTestId("doc-analysis-gaps");
      expect(within(gaps).getByText("No gap has been found yet. Gaps appear here as tickets are classified.")).toBeInTheDocument();
      expect(screen.getByRole("tab", { name: /Gaps/ })).toHaveTextContent("Gaps0");

      await act(async () => {
        await jest.advanceTimersByTimeAsync(3_000);
      });

      expect(within(gaps).getByText("No ticket in this window is missing documentation or conflicts with it.")).toBeInTheDocument();
      expect(screen.queryByTestId("doc-analysis-gap-row")).not.toBeInTheDocument();
    });

    it("does not say the window has no gaps when no ticket has been classified", async () => {
      setMockUrlParamsInitial({ tab: "gaps" });
      const counts = { ...example.counts, correct: 0, missing: 0, incorrect: 0, notApplicable: 0, unclassified: 8, docsChanged: 0 };
      mockApi(ok(withRun({ state: "daily_limit_reached" }, { ...example, counts, gaps: [], results: [] })));

      renderPage();
      await findBody();

      const gaps = screen.getByTestId("doc-analysis-gaps");
      expect(within(gaps).getByText("No ticket in this window has been classified yet.")).toBeInTheDocument();
    });

    it("speaks only for the classified tickets while others are not classified", async () => {
      setMockUrlParamsInitial({ tab: "gaps" });
      const results = example.results.filter(({ classification }) => classification === "correct" || classification === "not_applicable");
      const counts = { ...example.counts, missing: 0, incorrect: 0, unclassified: 6, docsChanged: 0 };
      mockApi(ok(withRun({ state: "daily_limit_reached" }, { ...example, counts, gaps: [], results })));

      renderPage();
      await findBody();

      const gaps = screen.getByTestId("doc-analysis-gaps");
      expect(within(gaps).getByText("No ticket classified so far is missing documentation or conflicts with it.")).toBeInTheDocument();
    });

    it("shows no gaps for an API that sends none", async () => {
      setMockUrlParamsInitial({ tab: "gaps" });
      const { gaps: _gaps, ...withoutGaps } = example;
      mockApi(ok(withoutGaps as DocAnalysisData));

      renderPage();
      await findBody();

      expect(screen.getByRole("tab", { name: /Gaps/ })).toHaveTextContent("Gaps0");
      expect(screen.queryByTestId("doc-analysis-gap-row")).not.toBeInTheDocument();
    });

    it("shows 15 gaps a page and moves between pages", async () => {
      setMockUrlParamsInitial({ tab: "gaps" });
      mockApi(
        ok({
          ...example,
          gaps: Array.from({ length: 16 }, (_, index) => ({
            kind: "missing" as const,
            page: `guides/page-${String(index + 1).padStart(2, "0")}.md`,
            count: 1,
            ticketIds: ["4"],
          })),
        })
      );

      renderPage();
      await findBody();

      const gaps = screen.getByTestId("doc-analysis-gaps");
      expect(gapRows()).toHaveLength(15);
      expect(within(gaps).getByText("Page 1 of 2")).toBeInTheDocument();
      expect(within(gaps).getByRole("button", { name: "Previous" })).toBeDisabled();

      fireEvent.click(within(gaps).getByRole("button", { name: "Next" }));

      expect(gapRows()).toHaveLength(1);
      expect(gapRows()[0]).toHaveTextContent("guides/page-16.md");
      expect(within(gaps).getByRole("button", { name: "Next" })).toBeDisabled();
    });
  });

  describe("prompts", () => {
    it("opens the prompts dialog from the page header", async () => {
      renderPage();
      await findBody();
      expect(screen.queryByTestId("doc-prompt-dialog")).not.toBeInTheDocument();

      fireEvent.click(screen.getByRole("button", { name: "Prompts" }));

      expect(await screen.findByTestId("doc-prompt-dialog-text")).toHaveValue("Classify the thread.");
    });

    it("loads the window again once the dialog closes after a prompt is saved", async () => {
      renderPage();
      await findBody();
      fireEvent.click(screen.getByRole("button", { name: "Prompts" }));
      fireEvent.change(await screen.findByTestId("doc-prompt-dialog-text"), { target: { value: "Classify the thread well." } });

      fireEvent.click(screen.getByRole("button", { name: "Save" }));
      await screen.findByText(/Saved as version 5/);
      expect(analysisRequests()).toHaveLength(1);
      fireEvent.click(screen.getByRole("button", { name: "Close" }));

      await waitFor(() => expect(analysisRequests()).toHaveLength(2));
      expect(analysisRequests()[1]).toBe(analysisRequests()[0]);
    });

    it("asks for the window once only when the dialog closes with nothing saved", async () => {
      renderPage();
      await findBody();
      fireEvent.click(screen.getByRole("button", { name: "Prompts" }));
      await screen.findByTestId("doc-prompt-dialog-text");

      fireEvent.click(screen.getByRole("button", { name: "Close" }));

      await waitFor(() => expect(screen.queryByTestId("doc-prompt-dialog")).not.toBeInTheDocument());
      expect(analysisRequests()).toHaveLength(1);
    });
  });

  describe("run state", () => {
    it("shows the run's progress for this window", async () => {
      mockApi(ok(withRun({ state: "running", progress: { ...window, done: 10, total: 40 } })));

      renderPage();

      const notice = await screen.findByTestId("doc-analysis-run");
      expect(notice).toHaveTextContent("Classifying tickets against the documentation... 10 of 40 done");
      expect(within(notice).getByText("25%")).toBeInTheDocument();
      expect(notice).toHaveTextContent("A large window fills in over time.");
    });

    it("says it is finding the tickets before the run has counted them", async () => {
      mockApi(ok(withRun({ state: "running", progress: { ...window, done: 0, total: 0 } })));

      renderPage();

      const notice = await screen.findByTestId("doc-analysis-run");
      expect(notice).toHaveTextContent("Finding the tickets to classify...");
      expect(within(notice).queryByText(/%/)).not.toBeInTheDocument();
    });

    it.each<[string, DocAnalysisRun, string[]]>([
      [
        "busy with another window",
        { state: "busy", progress: { from: "2026-01-01", to: "2026-01-14", done: 5, total: 20 } },
        ["Another window is being analysed (1 – 14 Jan 2026): 5 of 20 done.", "This window starts once it finishes"],
      ],
      ["busy elsewhere", { state: "busy" }, ["Another analysis is running.", "This window starts once it finishes"]],
      [
        "source unavailable",
        {
          state: "source_unavailable",
          reason: "The documentation could not be fetched from GitHub, and no earlier copy is held.",
          retryAt: "2026-03-26T09:25:00Z",
        },
        [
          "The documentation could not be read, so no tickets are being classified.",
          "The documentation could not be fetched from GitHub, and no earlier copy is held.",
          "It is tried again on a visit after 26 Mar 2026, 09:25 UTC.",
        ],
      ],
      [
        "provider outage",
        { state: "provider_outage", retryAt: "2026-03-26T09:25:00Z" },
        ["The LLM provider is failing, so classification has paused.", "It resumes on a visit after 26 Mar 2026, 09:25 UTC."],
      ],
      [
        "rejected by the provider",
        { state: "provider_rejecting", retryAt: "2026-03-26T09:25:00Z" },
        [
          "The LLM provider is rejecting the classification requests, so classification has stopped.",
          "Waiting will not fix this. An administrator needs to fix the model, the gateway in front of it or the documentation analysis settings.",
          "Once that is fixed, a visit after 26 Mar 2026, 09:25 UTC tries again.",
        ],
      ],
      [
        "in a state the page does not know",
        { state: "paused_for_maintenance" } as unknown as DocAnalysisRun,
        ["The analysis reports a state this page does not recognise: paused_for_maintenance."],
      ],
      [
        "Slack outage",
        { state: "slack_outage", retryAt: "2026-03-26T09:25:00Z" },
        ["Slack is not returning ticket threads, so classification has paused.", "It resumes on a visit after 26 Mar 2026, 09:25 UTC."],
      ],
      [
        "daily limit reached",
        { state: "daily_limit_reached" },
        ["The daily limit on tickets classified has been reached.", "classified on a later visit"],
      ],
      [
        "failed",
        { state: "failed", retryAt: "2026-03-26T09:25:00Z" },
        ["The analysis run failed.", "It is tried again on a visit after 26 Mar 2026, 09:25 UTC."],
      ],
      [
        "no prompt",
        { state: "no_prompt" },
        [
          "A prompt that documentation analysis needs is not in use, so no ticket can be classified.",
          "and of the routing prompt when tickets are routed by",
        ],
      ],
    ])("explains a run that is %s and keeps the saved results on screen", async (_label, run, messages) => {
      mockApi(ok(withRun(run)));

      renderPage();

      const notice = await screen.findByTestId("doc-analysis-run");
      for (const message of messages) expect(notice).toHaveTextContent(message);
      expect(results()).toHaveLength(5);
      expect(screen.getByTestId("doc-analysis-count-incorrect")).toHaveTextContent("1");
    });

    it("shows no run message when the run is idle", async () => {
      renderPage();
      await findBody();

      expect(screen.queryByTestId("doc-analysis-run")).not.toBeInTheDocument();
    });

    it("polls every 3 seconds while running or busy and stops once idle", async () => {
      jest.useFakeTimers();
      mockApi(
        sequence(
          withRun({ state: "busy", progress: { from: "2026-01-01", to: "2026-01-14", done: 5, total: 20 } }),
          withRun({ state: "running", progress: { ...window, done: 1, total: 4 } }),
          example
        )
      );

      renderPage();

      expect(await screen.findByText(/Another window is being analysed/)).toBeInTheDocument();
      expect(analysisRequests()).toHaveLength(1);

      await act(async () => {
        jest.advanceTimersByTime(3000);
      });
      await waitFor(() => expect(screen.getByTestId("doc-analysis-run")).toHaveTextContent("1 of 4 done"));

      await act(async () => {
        jest.advanceTimersByTime(3000);
      });
      await waitFor(() => expect(screen.queryByTestId("doc-analysis-run")).not.toBeInTheDocument());
      expect(analysisRequests()).toHaveLength(3);

      await act(async () => {
        jest.advanceTimersByTime(30000);
      });
      expect(analysisRequests()).toHaveLength(3);
    });

    it("keeps polling after a window change while another window's run has not moved, rather than calling it stalled", async () => {
      // Another window's run is active and has not moved between the two requests.
      const busy = withRun({ state: "busy", progress: { from: "2026-01-05", to: "2026-01-18", done: 5, total: 40 } });
      mockApi(ok(busy));
      renderPage();
      await findBody();

      fireEvent.click(screen.getByTestId("doc-analysis-date-filter"));
      fireEvent.click(await screen.findByRole("option", { name: "Last Week" }));
      await waitFor(() => expect(analysisRequests()).toHaveLength(2));
      await act(async () => {});

      expect(screen.queryByTestId("doc-analysis-stalled")).not.toBeInTheDocument();
      await waitFor(() => expect(analysisRequests().length).toBeGreaterThanOrEqual(3), { timeout: 5000 });
    }, 15000);

    it("backs off while a run shows no progress, and polls every 3 seconds again once it moves", async () => {
      jest.useFakeTimers();
      const running = (done: number) => withRun({ state: "running", progress: { ...window, done, total: 40 } });
      mockApi(sequence(running(1), running(1), running(1), running(2), running(3)));
      const advance = async (ms: number) => {
        await act(async () => {
          jest.advanceTimersByTime(ms);
        });
      };

      renderPage();
      await findBody();
      expect(analysisRequests()).toHaveLength(1);

      await advance(3000);
      expect(analysisRequests()).toHaveLength(2);
      await advance(5900);
      expect(analysisRequests()).toHaveLength(2);
      await advance(100);
      expect(analysisRequests()).toHaveLength(3);
      await advance(11900);
      expect(analysisRequests()).toHaveLength(3);
      await advance(100);
      expect(analysisRequests()).toHaveLength(4);
      await waitFor(() => expect(screen.getByTestId("doc-analysis-run")).toHaveTextContent("2 of 40 done"));
      const afterProgress = analysisRequests().length;
      await advance(3000);
      expect(analysisRequests()).toHaveLength(afterProgress + 1);
    });

    it("stops polling after 40 minutes without progress, and says so", async () => {
      jest.useFakeTimers();
      mockApi(ok(withRun({ state: "busy" })));

      renderPage();
      await findBody();
      for (let elapsed = 0; elapsed < DOC_ANALYSIS_STALL_MS + 60_000; elapsed += 10_000) {
        await act(async () => {
          jest.advanceTimersByTime(10_000);
        });
      }

      expect(await screen.findByTestId("doc-analysis-stalled")).toHaveTextContent(
        "The run has shown no progress for 40 minutes, so the page has stopped checking. Reload the page to check again."
      );
      // About one poll every 30 seconds once backed off, far fewer than one every 3 seconds.
      expect(analysisRequests().length).toBeLessThan(DOC_ANALYSIS_STALL_MS / 30_000 + 10);
      const stoppedAt = analysisRequests().length;
      for (let elapsed = 0; elapsed < 10 * 60_000; elapsed += 10_000) {
        await act(async () => {
          jest.advanceTimersByTime(10_000);
        });
      }
      expect(analysisRequests()).toHaveLength(stoppedAt);
      expect(screen.getByTestId("doc-analysis-run")).toHaveTextContent("Another analysis is running.");
    });

    it("does not ask again when the tab regains focus or the network comes back, as a request may start a run", async () => {
      renderPage();
      await findBody();

      await act(async () => {
        focusManager.setFocused(false);
        focusManager.setFocused(true);
        onlineManager.setOnline(false);
        onlineManager.setOnline(true);
      });
      expect(analysisRequests()).toHaveLength(1);
    });

    it("does not poll a stopped run", async () => {
      jest.useFakeTimers();
      mockApi(ok(withRun({ state: "daily_limit_reached" })));

      renderPage();
      await findBody();

      await act(async () => {
        jest.advanceTimersByTime(30000);
      });
      expect(analysisRequests()).toHaveLength(1);
    });

    it("keeps the last reply on screen when polls fail, and stops after the maximum in a row", async () => {
      jest.useFakeTimers();
      mockApi(sequence(withRun({ state: "running", progress: { ...window, done: 1, total: 4 } }), () => ({ status: 422, body: {} })));

      renderPage();
      await findBody();

      for (let failed = 1; failed <= MAX_SUMMARY_POLL_FAILURES; failed++) {
        await act(async () => {
          jest.advanceTimersByTime(3000);
        });
        await waitFor(() => expect(analysisRequests()).toHaveLength(1 + failed));
      }

      await waitFor(() =>
        expect(screen.getByTestId("doc-analysis-refresh-failing")).toHaveTextContent(`stopped after ${MAX_SUMMARY_POLL_FAILURES} attempts`)
      );
      expect(results()).toHaveLength(5);
      await act(async () => {
        jest.advanceTimersByTime(30000);
      });
      expect(analysisRequests()).toHaveLength(1 + MAX_SUMMARY_POLL_FAILURES);
    });
  });
});
