/**
 * Rendered against the real prompt hooks and a real QueryClient; only `fetch` is mocked, at the
 * API-route level, with replies shaped like the backend's `DocAnalysisPromptsUI`.
 */

import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { useState } from "react";
import type { DocAnalysisPrompts } from "../../../lib/types/documentation-analysis";
import DocAnalysisPromptDialog from "../prompt-dialog";

jest.mock("next-auth/react", () => ({
  getCsrfToken: jest.fn(() => Promise.resolve("mock-csrf-token")),
  signOut: jest.fn(() => Promise.resolve()),
}));

const PROMPTS_URL = "/api/documentation-analysis/prompts";
const WINDOW_KEY = ["documentation-analysis", "2026-03-10", "2026-03-23"];
const ENABLED_KEY = ["documentation-analysis", "enabled"];

const routed: DocAnalysisPrompts = {
  prompts: [
    { key: "documentation_classification", version: 4, content: "Classify the thread." },
    { key: "documentation_routing", version: 2, content: "Route the thread to {{max_areas}} areas." },
  ],
  maxCharacters: 40,
  maxSavesPerDay: 5,
};

type MockReply = { status: number; body?: unknown };
type SaveReply = MockReply | Promise<MockReply>;
type SaveBody = { version?: number; content: string };

const originalFetch = global.fetch;

/** Lists `listReplies` in turn, repeating the last, and answers each save with `saveReply`. */
function mockApi(listReplies: (DocAnalysisPrompts | MockReply)[], saveReply: (key: string, body: SaveBody) => SaveReply = saved) {
  let lists = 0;
  global.fetch = jest.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    let reply: SaveReply;
    if (url === PROMPTS_URL) {
      const next = listReplies[Math.min(lists++, listReplies.length - 1)];
      reply = "status" in next ? next : { status: 200, body: next };
    } else if (url.startsWith(`${PROMPTS_URL}/`) && init?.method === "PUT") {
      reply = saveReply(decodeURIComponent(url.slice(PROMPTS_URL.length + 1)), JSON.parse(String(init.body)) as SaveBody);
    } else {
      throw new Error(`Unexpected fetch: ${init?.method ?? "GET"} ${url}`);
    }
    const { status, body } = await reply;
    return { ok: status >= 200 && status < 300, status, json: async () => body } as Response;
  }) as jest.MockedFunction<typeof fetch>;
}

/** Like the backend, answers a save with the next version of the text sent. */
function saved(key: string, body: SaveBody): MockReply {
  return { status: 200, body: { key, version: (body.version ?? 0) + 1, content: body.content } };
}

const fetchCalls = () => (global.fetch as jest.MockedFunction<typeof fetch>).mock.calls;
const listRequests = () => fetchCalls().filter(([input]) => String(input) === PROMPTS_URL);
const saveRequests = () =>
  fetchCalls()
    .filter(([, init]) => init?.method === "PUT")
    .map(([input, init]) => ({ url: String(input), init: init as RequestInit, body: JSON.parse(String(init?.body)) as SaveBody }));

function Harness({ onOpenChange }: { onOpenChange: (open: boolean) => void }) {
  const [open, setOpen] = useState(true);
  return (
    <>
      <button type="button" onClick={() => setOpen(true)}>
        Reopen
      </button>
      <DocAnalysisPromptDialog
        open={open}
        onOpenChange={(next) => {
          setOpen(next);
          onOpenChange(next);
        }}
      />
    </>
  );
}

function renderDialog({ open = true }: { open?: boolean } = {}) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  // What the page behind the dialog holds: a window's results and the feature flag.
  queryClient.setQueryData(WINDOW_KEY, { results: [] });
  queryClient.setQueryData(ENABLED_KEY, true);
  const onOpenChange = jest.fn();
  render(
    <QueryClientProvider client={queryClient}>
      {open ? <Harness onOpenChange={onOpenChange} /> : <DocAnalysisPromptDialog open={false} onOpenChange={onOpenChange} />}
    </QueryClientProvider>
  );
  return { queryClient, onOpenChange };
}

const textBox = () => screen.findByTestId("doc-prompt-dialog-text") as Promise<HTMLTextAreaElement>;
const version = () => screen.getByTestId("doc-prompt-dialog-version").textContent;
const saveButton = () => screen.getByRole("button", { name: "Save" });
const closeDialog = () => fireEvent.click(screen.getByRole("button", { name: "Close" }));

async function edit(text: string) {
  fireEvent.change(await textBox(), { target: { value: text } });
}

function pick(label: string | RegExp) {
  fireEvent.click(screen.getByTestId("doc-prompt-dialog-kind"));
  fireEvent.click(screen.getByRole("option", { name: label }));
}

describe("DocAnalysisPromptDialog", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockApi([routed]);
  });

  afterEach(() => {
    global.fetch = originalFetch;
  });

  describe("showing the prompts", () => {
    it("opens on the first prompt with its version and text", async () => {
      renderDialog();

      expect(await textBox()).toHaveValue("Classify the thread.");
      expect(screen.getByRole("textbox", { name: "Documentation classification prompt" })).toBeInTheDocument();
      expect(version()).toBe("Version 4");
      expect(screen.getByText("Used to judge whether the documentation answers what each closed ticket asked.")).toBeInTheDocument();
      expect(screen.getByTestId("doc-prompt-dialog-length")).toHaveTextContent("20 / 40");
      expect(saveButton()).toBeDisabled();
    });

    it("asks for the prompts with the CSRF token", async () => {
      renderDialog();
      await textBox();

      expect(listRequests()).toHaveLength(1);
      expect(listRequests()[0][1]?.headers).toMatchObject({ "X-CSRF-Token": "mock-csrf-token" });
    });

    it("says how many times a prompt can be saved in a day", async () => {
      renderDialog();
      await textBox();

      expect(screen.getByText(/Each prompt can be saved 5 times in any 24 hours\./)).toBeInTheDocument();
    });

    it("shows another prompt when it is chosen in the dropdown", async () => {
      renderDialog();
      await textBox();

      pick("Area routing");

      expect(await textBox()).toHaveValue("Route the thread to {{max_areas}} areas.");
      expect(version()).toBe("Version 2");
      expect(screen.getByText(/\{\{max_areas\}\} is replaced with the number of areas allowed per ticket/)).toBeInTheDocument();
    });

    it("lists a prompt it has no name for by its key", async () => {
      mockApi([{ ...routed, prompts: [...routed.prompts, { key: "documentation_page_ranking", version: 1, content: "Rank the pages." }] }]);
      renderDialog();
      await textBox();

      pick("Documentation page ranking");

      expect(await textBox()).toHaveValue("Rank the pages.");
      expect(screen.getByText("Used by the documentation analysis.")).toBeInTheDocument();
    });

    it("asks for nothing while closed", async () => {
      renderDialog({ open: false });

      await waitFor(() => expect(screen.queryByTestId("doc-prompt-dialog")).not.toBeInTheDocument());
      expect(global.fetch).not.toHaveBeenCalled();
    });

    it("shows a loading state until the prompts arrive", async () => {
      renderDialog();

      expect(screen.getByText("Loading prompts...")).toBeInTheDocument();
      expect(screen.queryByTestId("doc-prompt-dialog-text")).not.toBeInTheDocument();
      await textBox();
      expect(screen.queryByText("Loading prompts...")).not.toBeInTheDocument();
    });

    it("offers another try when the prompts cannot be loaded", async () => {
      mockApi([{ status: 500, body: {} }, routed]);
      renderDialog();

      expect(await screen.findByText("Failed to load the prompts. Please try again.")).toBeInTheDocument();

      fireEvent.click(screen.getByRole("button", { name: "Try again" }));

      expect(await textBox()).toHaveValue("Classify the thread.");
    });

    it("loads the prompts again each time it is opened", async () => {
      mockApi([routed, { ...routed, prompts: [{ key: "documentation_classification", version: 5, content: "Classify it again." }] }]);
      renderDialog();
      await textBox();

      closeDialog();
      fireEvent.click(screen.getByRole("button", { name: "Reopen" }));

      await waitFor(async () => expect(await textBox()).toHaveValue("Classify it again."));
      expect(version()).toBe("Version 5");
      expect(listRequests()).toHaveLength(2);
    });

    it.each([
      [{ status: 403, body: { error: "Forbidden" } }, "You do not have permission to view the documentation analysis prompts."],
      [{ status: 500, body: { code: "ANALYSIS_PROMPT_LOAD_FAILED" } }, "The prompts could not be loaded on the server."],
      [{ status: 502, body: {} }, "Failed to load the prompts. Please try again."],
    ])("explains a failure to load the prompts", async (reply, message) => {
      mockApi([reply]);
      renderDialog();

      expect(await screen.findByText(message)).toBeInTheDocument();
      expect(screen.queryByTestId("doc-prompt-dialog-text")).not.toBeInTheDocument();
    });

    it("warns that a prompt with no version in use stops the analysis, and saves it against none", async () => {
      mockApi([{ ...routed, prompts: [{ key: "documentation_classification", content: "" }] }]);
      renderDialog();

      expect(await textBox()).toHaveValue("");
      expect(version()).toBe("No version in use");
      expect(
        screen.getByText("No version of this prompt is in use, so the analysis cannot run. Save one to start it.")
      ).toBeInTheDocument();

      await edit("Classify the thread.");
      fireEvent.click(saveButton());

      expect(await screen.findByTestId("doc-prompt-dialog-notice")).toHaveTextContent("Saved as version 1.");
      expect(saveRequests()[0].body).toEqual({ content: "Classify the thread." });
      expect(version()).toBe("Version 1");
    });
  });

  describe("editing", () => {
    it("marks the prompt as changed and lets it be saved once its text differs", async () => {
      renderDialog();

      await edit("Classify the thread well.");

      expect(version()).toBe("Version 4 · unsaved changes");
      expect(screen.getByTestId("doc-prompt-dialog-length")).toHaveTextContent("25 / 40");
      expect(saveButton()).toBeEnabled();
    });

    it("does not count text typed back to what is in use as a change", async () => {
      renderDialog();
      await edit("Classify the thread well.");

      await edit("Classify the thread.");

      expect(version()).toBe("Version 4");
      expect(saveButton()).toBeDisabled();
      expect(screen.queryByRole("button", { name: "Discard changes" })).not.toBeInTheDocument();
    });

    it("puts the text in use back when the changes are discarded", async () => {
      renderDialog();
      await edit("Classify the thread well.");

      fireEvent.click(screen.getByRole("button", { name: "Discard changes" }));

      expect(await textBox()).toHaveValue("Classify the thread.");
      expect(saveButton()).toBeDisabled();
    });

    it("keeps the changes to one prompt while another is shown", async () => {
      renderDialog();
      await edit("Classify the thread well.");

      pick("Area routing");
      expect(await textBox()).toHaveValue("Route the thread to {{max_areas}} areas.");
      expect(saveButton()).toBeDisabled();
      pick("Documentation classification (edited)");

      expect(await textBox()).toHaveValue("Classify the thread well.");
      expect(saveButton()).toBeEnabled();
    });

    it.each(["", "  \n "])("does not save an empty prompt", async (text) => {
      renderDialog();

      await edit(text);

      expect(saveButton()).toBeDisabled();
    });

    it("does not save a prompt longer than the backend accepts", async () => {
      renderDialog();

      await edit("x".repeat(41));

      expect(saveButton()).toBeDisabled();
      expect(await textBox()).toHaveAttribute("aria-invalid", "true");
      expect(screen.getByTestId("doc-prompt-dialog-length")).toHaveTextContent("41 / 40");
      expect(screen.getByTestId("doc-prompt-dialog-length")).toHaveClass("text-destructive");
    });
  });

  describe("saving", () => {
    it("sends the text with the version it was written against, and shows the new version", async () => {
      renderDialog();
      await textBox();
      pick("Area routing");
      await edit("Route to {{max_areas}} areas.");

      fireEvent.click(saveButton());

      expect(await screen.findByTestId("doc-prompt-dialog-notice")).toHaveTextContent(
        "Saved as version 3. Tickets are analysed again with it once you close this dialog."
      );
      const [request] = saveRequests();
      expect(request.url).toBe("/api/documentation-analysis/prompts/documentation_routing");
      expect(request.body).toEqual({ version: 2, content: "Route to {{max_areas}} areas." });
      expect(request.init.headers).toMatchObject({ "X-CSRF-Token": "mock-csrf-token", "Content-Type": "application/json" });
      expect(version()).toBe("Version 3");
      expect(await textBox()).toHaveValue("Route to {{max_areas}} areas.");
      expect(saveButton()).toBeDisabled();
      // The saved text came back with the reply: the list is not asked for again.
      expect(listRequests()).toHaveLength(1);
    });

    it("saves a second edit against the version the first one made", async () => {
      renderDialog();
      await edit("Classify the thread well.");
      fireEvent.click(saveButton());
      await screen.findByTestId("doc-prompt-dialog-notice");

      await edit("Classify the thread very well.");
      expect(screen.queryByTestId("doc-prompt-dialog-notice")).not.toBeInTheDocument();
      fireEvent.click(saveButton());

      await waitFor(() => expect(version()).toBe("Version 6"));
      expect(saveRequests().map((request) => request.body.version)).toEqual([4, 5]);
    });

    it("stays open until a save in progress has been answered", async () => {
      let answer: (reply: MockReply) => void = () => {};
      mockApi([routed], (key, body) => new Promise<MockReply>((resolve) => (answer = () => resolve(saved(key, body)))));
      const { onOpenChange } = renderDialog();
      await edit("Classify the thread well.");

      fireEvent.click(saveButton());
      expect(await screen.findByRole("button", { name: "Saving..." })).toBeDisabled();
      closeDialog();

      expect(onOpenChange).not.toHaveBeenCalled();
      expect(screen.getByTestId("doc-prompt-dialog")).toBeInTheDocument();

      answer({ status: 200 });
      expect(await screen.findByTestId("doc-prompt-dialog-notice")).toHaveTextContent("Saved as version 5.");
    });

    it("loads the window on the page again once the dialog closes after a save", async () => {
      const { queryClient, onOpenChange } = renderDialog();
      await edit("Classify the thread well.");
      fireEvent.click(saveButton());
      await screen.findByTestId("doc-prompt-dialog-notice");
      expect(queryClient.getQueryState(WINDOW_KEY)?.isInvalidated).toBe(false);

      closeDialog();

      expect(onOpenChange).toHaveBeenLastCalledWith(false);
      await waitFor(() => expect(queryClient.getQueryState(WINDOW_KEY)?.isInvalidated).toBe(true));
      expect(queryClient.getQueryState(ENABLED_KEY)?.isInvalidated).toBe(false);
    });

    it("leaves the page as it is when the dialog closes with nothing saved", async () => {
      const { queryClient, onOpenChange } = renderDialog();
      await textBox();

      closeDialog();

      expect(onOpenChange).toHaveBeenLastCalledWith(false);
      await waitFor(() => expect(screen.queryByTestId("doc-prompt-dialog")).not.toBeInTheDocument());
      expect(queryClient.getQueryState(WINDOW_KEY)?.isInvalidated).toBe(false);
    });

    it("keeps the text and offers the latest version when someone else saved first", async () => {
      mockApi(
        [routed, { ...routed, prompts: [{ key: "documentation_classification", version: 5, content: "Classify it their way." }] }],
        () => ({ status: 409, body: { code: "DOCUMENTATION_ANALYSIS_PROMPT_CONFLICT" } })
      );
      renderDialog();
      await edit("Classify the thread my way.");

      fireEvent.click(saveButton());

      expect(await screen.findByTestId("doc-prompt-dialog-notice")).toHaveTextContent(
        "Someone else saved this prompt while you were editing, so yours was not saved."
      );
      expect(await textBox()).toHaveValue("Classify the thread my way.");
      expect(saveButton()).toBeDisabled();
      expect(screen.queryByRole("button", { name: "Discard changes" })).not.toBeInTheDocument();

      fireEvent.click(screen.getByRole("button", { name: "Load latest version" }));

      await waitFor(async () => expect(await textBox()).toHaveValue("Classify it their way."));
      expect(version()).toBe("Version 5");
      expect(screen.queryByTestId("doc-prompt-dialog-notice")).not.toBeInTheDocument();
    });

    it("still saves an edit of the other prompt against the version it was written against once the latest is loaded", async () => {
      const theirs: DocAnalysisPrompts = {
        ...routed,
        prompts: [
          { key: "documentation_classification", version: 5, content: "Classify it their way." },
          { key: "documentation_routing", version: 3, content: "Route it their way." },
        ],
      };
      mockApi([routed, theirs], () => ({ status: 409, body: { code: "DOCUMENTATION_ANALYSIS_PROMPT_CONFLICT" } }));
      renderDialog();
      await edit("Classify the thread my way.");
      pick("Area routing");
      await edit("Route it my way.");
      pick(/Documentation classification/);
      fireEvent.click(saveButton());
      fireEvent.click(await screen.findByRole("button", { name: "Load latest version" }));
      await waitFor(async () => expect(await textBox()).toHaveValue("Classify it their way."));

      pick(/Area routing/);
      expect(await textBox()).toHaveValue("Route it my way.");
      fireEvent.click(saveButton());

      await waitFor(() => expect(saveRequests()).toHaveLength(2));
      expect(saveRequests()[1].url).toBe(`${PROMPTS_URL}/documentation_routing`);
      expect(saveRequests()[1].body).toEqual({ version: 2, content: "Route it my way." });
      expect(await screen.findByTestId("doc-prompt-dialog-notice")).toHaveTextContent("Someone else saved this prompt");
    });

    it.each([
      [
        { status: 400, body: { code: "DOCUMENTATION_ANALYSIS_PROMPT_INVALID", detail: "The prompt must not be empty." } },
        "The prompt must not be empty.",
      ],
      [{ status: 403, body: { error: "Forbidden" } }, "You do not have permission to change this prompt."],
      [
        {
          status: 429,
          body: {
            code: "DOCUMENTATION_ANALYSIS_PROMPT_SAVE_LIMIT",
            detail:
              "This prompt has been saved 5 times in the last 24 hours, the most allowed. It can be saved again after 2026-12-21 14:32 UTC.",
          },
        },
        "It can be saved again after 2026-12-21 14:32 UTC.",
      ],
      [{ status: 429, body: {} }, "This prompt has been saved as often as is allowed in 24 hours. Try again later."],
      [
        { status: 404, body: { code: "DOCUMENTATION_ANALYSIS_PROMPT_UNKNOWN" } },
        "The documentation analysis no longer uses this prompt. Reopen the dialog to see the ones it does.",
      ],
      [{ status: 500, body: {} }, "Failed to save the prompt. Please try again."],
    ])("explains a refused save and keeps the text", async (reply, message) => {
      mockApi([routed], () => reply);
      const { queryClient } = renderDialog();
      await edit("Classify the thread well.");

      fireEvent.click(saveButton());

      expect(await screen.findByTestId("doc-prompt-dialog-notice")).toHaveTextContent(message);
      expect(await textBox()).toHaveValue("Classify the thread well.");
      expect(version()).toBe("Version 4 · unsaved changes");
      expect(saveButton()).toBeEnabled();
      expect(queryClient.getQueryState(WINDOW_KEY)?.isInvalidated).toBe(false);
    });
  });

  describe("closing with unsaved changes", () => {
    it("asks before closing, and goes on editing when told to", async () => {
      const { onOpenChange } = renderDialog();
      await edit("Classify the thread well.");

      closeDialog();

      expect(screen.getByRole("alert")).toHaveTextContent("You have unsaved changes.");
      expect(onOpenChange).not.toHaveBeenCalled();
      expect(screen.queryByRole("button", { name: "Save" })).not.toBeInTheDocument();

      fireEvent.click(screen.getByRole("button", { name: "Keep editing" }));

      expect(screen.queryByRole("alert")).not.toBeInTheDocument();
      expect(await textBox()).toHaveValue("Classify the thread well.");
      expect(saveButton()).toBeEnabled();
    });

    it("keeps asking, and stays open, when it is dismissed again", async () => {
      const { onOpenChange } = renderDialog();
      await edit("Classify the thread well.");
      closeDialog();

      fireEvent.keyDown(document.activeElement ?? document.body, { key: "Escape" });
      closeDialog();

      expect(screen.getByRole("alert")).toHaveTextContent("You have unsaved changes.");
      expect(onOpenChange).not.toHaveBeenCalled();
      expect(await textBox()).toHaveValue("Classify the thread well.");
    });

    it("stops asking once the text is back to what is in use", async () => {
      renderDialog();
      await edit("Classify the thread well.");
      closeDialog();

      await edit("Classify the thread.");

      expect(screen.queryByRole("alert")).not.toBeInTheDocument();
      expect(saveButton()).toBeDisabled();
    });

    it("asks even while the prompts cannot be shown", async () => {
      mockApi([routed, { status: 500, body: {} }], () => ({ status: 409, body: { code: "DOCUMENTATION_ANALYSIS_PROMPT_CONFLICT" } }));
      const { onOpenChange } = renderDialog();
      await edit("Classify the thread my way.");
      pick("Area routing");
      await edit("Route it my way.");
      pick(/Documentation classification/);
      fireEvent.click(saveButton());
      fireEvent.click(await screen.findByRole("button", { name: "Load latest version" }));
      expect(await screen.findByText("Failed to load the prompts. Please try again.")).toBeInTheDocument();

      closeDialog();

      expect(screen.getByRole("alert")).toHaveTextContent("You have unsaved changes.");
      expect(onOpenChange).not.toHaveBeenCalled();
    });

    it("asks when the unsaved changes are to a prompt other than the one shown", async () => {
      const { onOpenChange } = renderDialog();
      await edit("Classify the thread well.");
      pick("Area routing");

      closeDialog();

      expect(screen.getByRole("alert")).toHaveTextContent("You have unsaved changes.");
      expect(onOpenChange).not.toHaveBeenCalled();
    });

    it("drops the changes when told to close anyway", async () => {
      const { onOpenChange } = renderDialog();
      await edit("Classify the thread well.");
      closeDialog();

      fireEvent.click(screen.getByRole("button", { name: "Discard and close" }));

      expect(onOpenChange).toHaveBeenLastCalledWith(false);
      expect(saveRequests()).toHaveLength(0);

      fireEvent.click(screen.getByRole("button", { name: "Reopen" }));
      expect(await textBox()).toHaveValue("Classify the thread.");
      expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    });
  });
});
