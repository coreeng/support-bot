import { Given, Then, When } from "@cucumber/cucumber";
import { expect, Route } from "@playwright/test";
import { CustomWorld } from "./custom-world";

type IssuesWindow = { dateFrom: string; dateTo: string };

const DAY_MS = 24 * 60 * 60 * 1000;

/**
 * Two issues linked in the last week: org/repo#1 from a Team A ticket (and a Team B one), KEY-2 from a Team B
 * ticket only. Shaped as the UI's /api/issue-links route returns them, with ticket ids as strings.
 */
function linkedIssues(now: Date) {
  const daysAgo = (days: number) => new Date(now.getTime() - days * DAY_MS).toISOString();
  return [
    {
      url: "https://github.com/org/repo/issues/1",
      label: "org/repo#1",
      lastLinkedAt: daysAgo(1),
      tickets: [
        { id: "3", status: "closed", team: "team-a", linkedAt: daysAgo(2), escalatedTo: ["platform"] },
        { id: "4", status: "opened", team: "team-b", linkedAt: daysAgo(1), escalatedTo: [] },
      ],
    },
    {
      url: "https://example.com/browse/KEY-2",
      label: "KEY-2",
      lastLinkedAt: daysAgo(1),
      tickets: [{ id: "5", status: "closed", team: "team-b", linkedAt: daysAgo(1), escalatedTo: [] }],
    },
  ];
}

// Registered after the hooks.ts defaults, so these take precedence for the same URLs.
Given("the backend has issues linked to tickets", async function (this: CustomWorld) {
  this.testContext = this.testContext || {};
  this.testContext.issueLinkRequests = [] as IssuesWindow[];
  const now = new Date();

  await this.page.route("**/api/issue-links?*", async (route: Route) => {
    const params = new URL(route.request().url()).searchParams;
    (this.testContext.issueLinkRequests as IssuesWindow[]).push({
      dateFrom: params.get("dateFrom") ?? "",
      dateTo: params.get("dateTo") ?? "",
    });
    await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(linkedIssues(now)) });
  });

  // The ticket opened from the issues table, with the issue it is linked to.
  await this.page.route("**/api/tickets/3", async (route: Route) => {
    const linkedAt = new Date(now.getTime() - 2 * DAY_MS).toISOString();
    await route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify({
        id: "3",
        status: "closed",
        team: { name: "team-a", label: "Team A" },
        impact: "low",
        tags: [],
        escalations: [],
        query: { text: "The deploy pipeline fails at the build step.", date: linkedAt },
        logs: [{ event: "opened", date: linkedAt }],
        issueLinks: [{ url: "https://github.com/org/repo/issues/1", label: "org/repo#1" }],
      }),
    });
  });
});

When("user opens the {string} tab on the home page", async function (this: CustomWorld, tab: string) {
  await this.page.getByRole("tab", { name: tab }).click();
});

When("user opens ticket {string} from the issues table", async function (this: CustomWorld, ticketId: string) {
  await this.page.getByRole("button", { name: `Open ticket #${ticketId}` }).click();
});

Then("the issues should be requested for the last week", async function (this: CustomWorld) {
  await expect
    .poll(() => ((this.testContext?.issueLinkRequests as IssuesWindow[] | undefined) ?? []).length, { timeout: 10_000 })
    .toBeGreaterThan(0);
  const { dateFrom, dateTo } = (this.testContext.issueLinkRequests as IssuesWindow[])[0];
  expect((Date.parse(dateTo) - Date.parse(dateFrom)) / DAY_MS).toBe(7);
});

Then("the issues table should list {string}", async function (this: CustomWorld, label: string) {
  await expect(this.page.getByRole("table").getByRole("link", { name: label })).toBeVisible({ timeout: 10_000 });
});

Then("the issues table should not list {string}", async function (this: CustomWorld, label: string) {
  await expect(this.page.getByRole("table").getByRole("link", { name: label })).toHaveCount(0);
});

Then("the ticket should show the linked issue {string}", async function (this: CustomWorld, label: string) {
  const modal = this.page.locator('[data-testid="edit-ticket-modal"], [role="dialog"]').first();
  await expect(modal.getByText("Linked Issues")).toBeVisible({ timeout: 5000 });
  await expect(modal.getByRole("link", { name: label })).toBeVisible();
});

Then("the {string} tab should be open", async function (this: CustomWorld, tab: string) {
  await expect(this.page.getByRole("tab", { name: tab })).toHaveAttribute("aria-selected", "true", { timeout: 10_000 });
});

Then("the open tab should say {string}", async function (this: CustomWorld, text: string) {
  await expect(this.page.getByRole("tabpanel").getByText(text)).toBeVisible({ timeout: 5000 });
});

Then("the issue filters should not be shown", async function (this: CustomWorld) {
  const panel = this.page.getByRole("tabpanel");
  await expect(panel.getByRole("textbox", { name: "Search issues" })).toHaveCount(0);
  await expect(panel.getByRole("button", { name: /^Team/ })).toHaveCount(0);
  await expect(panel.getByRole("button", { name: /^Escalated To/ })).toHaveCount(0);
});
