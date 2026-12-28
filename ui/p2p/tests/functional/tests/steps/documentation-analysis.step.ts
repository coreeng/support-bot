import { Given, Then, When } from "@cucumber/cucumber";
import { expect, Route } from "@playwright/test";
import { CustomWorld } from "./custom-world";

type AnalysisWindow = { from: string; to: string };
type PromptSave = { key: string; version?: number; content: string };

const conflict = {
  ticketId: "101",
  channelId: "C123",
  queryTs: "1710000001.000100",
  raisedAt: "2026-08-25T10:00:00Z",
  classification: "incorrect",
  question: "How do I rotate a deploy key?",
  answerSummary: "Support said only the platform team can rotate keys.",
  tags: ["deploy-key"],
  docPaths: ["guides/keys.md"],
  evidenceQuote: "To rotate a key, run the rotate command.",
  rationale: "The page says tenants rotate keys; support said they cannot.",
  area: "guides",
  areas: ["guides"],
  docsVersion: "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678",
  docsChanged: false,
  analysedAt: "2026-09-09T12:00:00Z",
};

// Registered after the hooks.ts defaults, so these take precedence for the same URLs.
// The first reply is a run that has only just started, as on a first visit to a window; every
// later one has finished it, so the page reaches the results only by polling.
Given("the documentation analysis page is enabled", async function (this: CustomWorld) {
  this.testContext = this.testContext || {};
  this.testContext.docAnalysisRequests = [] as AnalysisWindow[];

  await this.page.route("**/api/documentation-analysis/enabled", async (route: Route) => {
    await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ enabled: true }) });
  });

  await this.page.route("**/api/documentation-analysis?*", async (route: Route) => {
    const params = new URL(route.request().url()).searchParams;
    const window: AnalysisWindow = { from: params.get("from") ?? "", to: params.get("to") ?? "" };
    const requests = this.testContext.docAnalysisRequests as AnalysisWindow[];
    requests.push(window);
    const firstVisit = requests.length === 1;
    await route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify({
        ...window,
        contextMode: "whole",
        counts: firstVisit
          ? {
              total: 1,
              correct: 0,
              missing: 0,
              incorrect: 0,
              notApplicable: 0,
              unclassified: 1,
              failed: 0,
              undetermined: 0,
              docsChanged: 0,
            }
          : {
              total: 1,
              correct: 0,
              missing: 0,
              incorrect: 1,
              notApplicable: 0,
              unclassified: 0,
              failed: 0,
              undetermined: 0,
              docsChanged: 0,
            },
        areas: firstVisit ? [] : [{ area: "guides", total: 1, correct: 0, missing: 0, incorrect: 1, notApplicable: 0 }],
        citedPages: firstVisit ? [] : [{ page: "guides/keys.md", count: 1, correct: 0, incorrect: 1, ticketIds: ["101"] }],
        missingByArea: [],
        gaps: firstVisit ? [] : [{ kind: "incorrect", page: "guides/keys.md", count: 1, ticketIds: ["101"] }],
        results: firstVisit ? [] : [conflict],
        run: firstVisit ? { state: "running", progress: { ...window, done: 0, total: 0 } } : { state: "idle" },
        documentation: { version: conflict.docsVersion, refreshedAt: "2026-09-09T06:00:00Z" },
      }),
    });
  });
});

Then(
  "the documentation analysis should be requested from {string} to {string}",
  async function (this: CustomWorld, from: string, to: string) {
    await expect
      .poll(() => (this.testContext?.docAnalysisRequests as AnalysisWindow[] | undefined) ?? [], { timeout: 10_000 })
      .toContainEqual({ from, to });
  }
);

Then(
  "the documentation analysis should list {string} as {string}",
  async function (this: CustomWorld, question: string, classification: string) {
    const result = this.page.locator('[data-testid="doc-analysis-result"]', { hasText: question });
    await expect(result).toBeVisible({ timeout: 15_000 });
    await expect(result).toContainText(classification);
  }
);

When("user opens the documentation analysis {string} tab", async function (this: CustomWorld, tab: string) {
  await this.page.getByRole("tab", { name: tab }).click();
});

Then(
  "the documentation analysis should show the gap {string} with {int} ticket(s)",
  async function (this: CustomWorld, page: string, tickets: number) {
    const gap = this.page.locator('[data-testid="doc-analysis-gap-row"]', { hasText: page });
    await expect(gap).toBeVisible({ timeout: 15_000 });
    await expect(gap.locator("td").nth(2)).toHaveText(String(tickets));
  }
);

Then("opening the gap {string} should list {string}", async function (this: CustomWorld, page: string, question: string) {
  await this.page.locator('[data-testid="doc-analysis-gap-row"]', { hasText: page }).click();
  await expect(this.page.locator('[data-testid="doc-analysis-gap-tickets"]')).toContainText(question);
});

Then("no documentation analysis run should be shown", async function (this: CustomWorld) {
  await expect(this.page.locator('[data-testid="doc-analysis-run"]')).toHaveCount(0, { timeout: 10_000 });
});

Then("the documentation analysis should not have been requested", async function (this: CustomWorld) {
  expect((this.testContext?.docAnalysisRequests as AnalysisWindow[] | undefined) ?? []).toHaveLength(0);
});

// Like the backend, a save answers with the next version of the text sent.
Given(
  "the documentation analysis sends classification prompt {string} and routing prompt {string}",
  async function (this: CustomWorld, classificationPrompt: string, routingPrompt: string) {
    this.testContext = this.testContext || {};
    this.testContext.docAnalysisPromptSaves = [] as PromptSave[];

    await this.page.route("**/api/documentation-analysis/prompts", async (route: Route) => {
      await route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          prompts: [
            { key: "documentation_classification", version: 4, content: classificationPrompt },
            { key: "documentation_routing", version: 2, content: routingPrompt },
          ],
          maxCharacters: 20000,
          maxSavesPerDay: 5,
        }),
      });
    });

    await this.page.route("**/api/documentation-analysis/prompts/*", async (route: Route) => {
      const key = new URL(route.request().url()).pathname.split("/").pop() ?? "";
      const { version, content } = route.request().postDataJSON() as { version?: number; content: string };
      (this.testContext.docAnalysisPromptSaves as PromptSave[]).push({ key, version, content });
      await route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({ key, version: (version ?? 0) + 1, content }),
      });
    });
  }
);

When("user selects the documentation analysis prompt {string}", async function (this: CustomWorld, promptLabel: string) {
  await this.page.locator('[data-testid="doc-prompt-dialog-kind"]').click();
  await this.page.getByRole("option", { name: promptLabel }).click();
});

When("user changes the documentation analysis prompt to {string}", async function (this: CustomWorld, promptText: string) {
  await this.page.locator('[data-testid="doc-prompt-dialog-text"]').fill(promptText);
});

When("user closes the documentation analysis prompt dialog", async function (this: CustomWorld) {
  this.testContext.docAnalysisRequestsBeforeClose = (this.testContext.docAnalysisRequests as AnalysisWindow[]).length;
  await this.page.locator('[data-testid="doc-prompt-dialog"]').getByRole("button", { name: "Close" }).click();
  await expect(this.page.locator('[data-testid="doc-prompt-dialog"]')).toHaveCount(0, { timeout: 5000 });
});

Then("the documentation analysis prompt should read {string}", async function (this: CustomWorld, promptText: string) {
  await expect(this.page.locator('[data-testid="doc-prompt-dialog-text"]')).toHaveValue(promptText, { timeout: 5000 });
});

Then("the documentation analysis prompt dialog should say {string}", async function (this: CustomWorld, message: string) {
  await expect(this.page.locator('[data-testid="doc-prompt-dialog-notice"]')).toContainText(message, { timeout: 5000 });
});

Then(
  "the {string} prompt should have been saved from version {int} as {string}",
  async function (this: CustomWorld, key: string, version: number, content: string) {
    expect(this.testContext.docAnalysisPromptSaves as PromptSave[]).toEqual([{ key, version, content }]);
  }
);

Then("the documentation analysis should be requested again", async function (this: CustomWorld) {
  const before = this.testContext.docAnalysisRequestsBeforeClose as number;
  await expect.poll(() => (this.testContext.docAnalysisRequests as AnalysisWindow[]).length, { timeout: 10_000 }).toBeGreaterThan(before);
});
