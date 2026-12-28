# User guide: ROLE_LEADERSHIP

Leadership role is for support leads who need visibility into metrics and trends but are not necessarily day-to-day ticket handlers. It is assigned to members of the leadership Slack group (`team.leadership.group-ref` in config).

This guide assumes you are also familiar with the [base user guide](./role-user.md).

## What leadership adds over the base role

`ROLE_LEADERSHIP` unlocks the metrics dashboards, the Support Summary page and the Documentation Analysis page. Everything else (viewing tickets on the home page, viewing escalations) is the same as any authenticated user.

## Metrics dashboard

### Stats page

The main dashboard. Useful for weekly reviews and spotting trends:

- **First response SLA** — distribution and percentile charts showing how quickly tickets received a first reply
- **Resolution SLA** — how long tickets took to close, broken down by week and by tag
- **Weekly ticket counts** — volume over time, good for spotting demand spikes
- **Escalation analysis**:
  - **Escalation rate**: the share of tickets opened in the window that were escalated. It is shown overall and over time, so it isn't skewed by ticket volume.
  - **Resolution, escalated vs not escalated**: p50/p90 time to resolve closed tickets, with escalated and not-escalated bars side by side. Tickets are measured to their last interaction, not to when the ticket was closed.
  - **Time before escalating**: p50/p90 of how long tickets opened in the window waited before their first manual escalation.
  - **Escalation rate by requesting team**: which teams' tickets get escalated most.
  - **Escalations by receiving team**: for each team escalated to, the number of escalations, how many are still open, and p50/p90 resolution time.
  - **Most-escalated topics**: escalation tags ranked by total time spent in escalation (count × average), with how long tickets waited before being manually escalated. Use this list to prioritise runbook and training work.
- **Top escalated tags this week** — quick view of which areas are generating the most escalation pressure

### SLA page

Percentile and bucket views for first-response and resolution times. Useful for reviewing SLA health against defined targets.

### Health page

Service health indicators.

## Support Summary

The **Support Summary** page (`/summary`) replaced the Knowledge Gaps page and is the best starting point for a periodic review. It is shown in the sidebar when the feature is enabled on your deployment. Pick a window with the dropdown at the top right. **Last Week**, **Last 2 Weeks** and **Last Month** are the whole business period before the current one: Monday to Friday of last week, the two weeks before this one, or the previous calendar month. **Custom** takes a from/to range of up to 92 days — about a quarter. The page then shows:

- How many tickets were raised in the window.
- **At a glance** — a short LLM-written narrative of what tenants asked about and why, plus the top driver, subject, feature and tenant team. Phrases with a dotted underline are claims the model backed with specific tickets: hover over one (or click or tap it) to see those tickets' one-line reasons, open the Slack thread, or open the ticket. They are examples, at most five per claim, so a claim counting more tickets shows only some of them. The model chose the citations itself, so treat them as pointers to check rather than proof.
- Breakdowns of **Top Support Areas** (drivers), **Top categories**, **Top knowledge gaps**, **Top products** (when product tags are configured), **Top Platform Features** and **Top Teams** (with each team's top product). Expand a row to see its five most recent tickets; click one to open the read-only ticket detail.

Opening the page classifies any closed-but-unclassified tickets in the window automatically — there is nothing to run. While that happens the narrative shows a progress bar; the page keeps polling until it is ready. Results are cached, so a window whose tickets have not changed loads instantly. If the narrative shows "unavailable", the breakdowns are still correct and the page retries later.

**View Prompts** shows the two prompts behind the page (ticket classification and summary generation), read-only.

### Focusing on one team group

If your deployment has team groups set up, a selector next to the window dropdown narrows the whole page — narrative, chips and every breakdown — to one group of tenant teams. A group is called a **Team group** by default, but your deployment may use another name, such as Domain. The strip above the cards shows which group is on screen (hover it to see its teams), and **Top Teams** ranks the teams within it. Clear the selector to go back to **All teams**.

The group is part of the page's address, so you can share or bookmark a link that opens straight on, say, last month for one group. Its first visit may take a moment while the narrative is written for that group; after that it loads instantly like any other window.

A group's totals are at most the whole window's: tickets with no team, or not raised by a tenant, belong to no group.

## Documentation Analysis

The **Documentation Analysis** page (`/documentation-analysis`) shows whether the documentation answers what tenants asked, so you can see which pages are missing or wrong. It is listed under **Support Summary** in the sidebar when the feature is enabled on your deployment, and it uses the same window dropdown.

Each closed ticket in the window gets one of four classifications:

- **Conflicts with support's answer** — the documentation and the answer support gave in the thread disagree. It does not say which one is wrong: the page may be out of date, or the answer may be. The ticket's details show the quoted passage beside a summary of support's answer so you can judge.
- **Missing** — the documentation does not cover the question. The ticket's details say where the answer belongs: the page it should be added to, or a new page, with a suggested heading. They also name the closest pages, if any.
- **Correct** — the documentation answers the question. The ticket's details show the page and the passage that answer it.
- **Not applicable** — not a question for the documentation, such as a request for a change to the platform.

The page leads with the gaps: counts for each classification (plus the tickets not yet classified, how many of those failed, and how many of the failed the model could not tell from the areas it was given), **Pages cited** with how many tickets each page answers or conflicts with, **Missing documentation by area**, counts for each area, and two tabs: **Tickets**, a table of the tickets themselves, conflicts and missing first, and **Gaps**, the missing and conflicting tickets grouped by the page that needs work, the gap with the most tickets first. A page's conflicts and its missing answers are separate gaps, so a page can be listed twice. A gap that reads **A new page** holds the missing tickets of one area whose answer no page that exists is the place for. Select a gap for its tickets. A gap holds only the tickets of the window shown. An area is a top-level directory of the documentation, and a ticket counts under the area of the page it cites or, when missing, of the page its answer belongs on. A missing ticket that needs a new page counts under the area of its closest page: where the documentation comes nearest, not necessarily what the question is about. A ticket that names no page is under **No area**. When the installation narrows the documentation by area (the `routed` context mode), the areas picked for the ticket before it was classified count too, so such a ticket counts under the first area picked. A ticket for which no area was picked is listed under **No area picked**: it was judged without any area's pages being read. Filter the table by classification, area or tag, and select a row for the ticket's details: the evidence, the documentation version it was judged against, and buttons to open it in Slack or as a ticket. The page also shows the documentation's current version and last refresh.

Opening the page starts the work: it classifies the window's tickets in the background and fills in as results are saved. There is nothing to run. Choosing another window does the same; a custom range is used only once you select **Apply**. A large window fills in over time, because a daily limit caps the tickets classified in any 24 hours; come back later to see the rest. Results already saved stay on the page whatever the analysis is doing.

**Prompts** (top right) shows the prompts the analysis uses and lets you change them. A saved change is in use straight away: results made with the previous text are no longer shown, and the window's tickets are classified again once you close the dialog. Because of that, each prompt can be saved only a few times in any 24 hours (five unless your operator changed it); a save over the limit is refused and the dialog says when the next is possible.

A result is not redone when the documentation changes: a ticket stays **Missing** after its page is written, and it shows the documentation version it was judged against. The page says how many results were judged against an earlier version and marks them **Older docs**. Use the window to compare periods, not to check whether a page you just wrote has closed a gap.

## What leadership cannot do

- **Edit tickets** — requires `ROLE_SUPPORT_ENGINEER`
- **Re-run ticket classification by hand** — the Support Summary classifies tickets on its own when you open it; if a window stays stuck on **Awaiting classification**, ask a support engineer, who can trigger it through the API.
- **Resolve escalations in the UI** — requires `ROLE_SUPPORT_ENGINEER`; closing a ticket closes its escalations. `ROLE_ESCALATION` only grants visibility into escalations assigned to your team, not the ability to resolve them.

## Common workflows

### Weekly metrics review

Open the Stats page and check:

1. Weekly ticket count — is volume trending up or down?
2. First-response SLA distribution — are most tickets getting a response within the target window?
3. Top escalated tags — are there recurring topics that could be addressed with runbooks or docs?
4. Escalation rate and escalations by receiving team: is the share of escalated tickets moving, and where are escalations waiting longest?

### Escalation trend investigation

The escalation charts on Stats let you filter by date range and drill into which tags and teams are driving escalations. If a tag is spiking, open the Support Summary for the same window — the **Top knowledge gaps** and **Top categories** cards, and the narrative, show what tenants were actually asking about.

### Sharing data

All dashboard pages render charts that can be screenshot for async reporting. The underlying data is not currently exportable from the UI directly — ask a support engineer if you need raw data (they can export it through the API).
