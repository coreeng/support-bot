# User guide: ROLE_SUPPORT_ENGINEER

Support engineers are the primary operators of the support bot. This role is assigned to members of the support Slack group (`team.support.group-ref` in config) and grants full ticket management capabilities plus access to all analytics.

This guide assumes you are also familiar with the [base user guide](./role-user.md).

## Working from Slack

Most of the ticket lifecycle happens directly in the support channel without needing to open the UI.

### Creating a ticket

When a tenant posts a question in the support channel, add the 👀 (`eyes`) reaction to their message. The bot will:

1. Create a ticket and record you as the assignee (if assignment is enabled — first reactor wins).
2. Add a 🎫 (`ticket`) reaction to confirm the ticket was created.
3. Post a form in the thread for you to fill in the ticket details (tags, impact, author's team).

Only support team members can trigger ticket creation — reactions from other users are silently ignored.

A few things to know:
- React to the **top-level message**, not a reply in the thread. Reactions on thread replies are ignored.
- Re-adding the reaction after removing it is safe — the handler is idempotent.
- If assignment is disabled on your deployment, the ticket is still created but not auto-assigned.

### Closing a ticket

When the issue is resolved, the bot posts a ✅ (`white_check_mark`) reaction on the original message automatically when the ticket is closed (via the UI or the bot's own close flow).

### Escalating a ticket

When a ticket is created, the bot posts a message in the thread with these buttons:

- **Full Summary** — opens a modal with the ticket summary
- **Escalate** — opens a modal to select the escalation team (only shown when the ticket is not yet closed)
- **Link Issues** — opens a modal to link the ticket to the issues tracking its work (see below)

Click **Escalate**, select the target team, and confirm. The bot will tag that team's Slack group in the thread, log the escalation against the ticket, and add a ⚠️ (`warning`) reaction to the original message. The escalation team must be in the support channel to see the tag.

### Linking a ticket to an issue

When a request turns into a larger piece of work tracked in an issue, or several requests are the same problem (for example during an outage), link the tickets to that issue:

1. Click **Link Issues** on the bot's message in the thread. It works on closed tickets too. A message the bot posted before Link Issues was released only gets the button the next time the ticket's status changes, so an older ticket that is already closed doesn't have it.
2. Paste the issue URLs, one per line (spaces or commas between them work too). Any web link works. `https://` is added if you leave it out, to a link with a path such as `github.com/org/repo/issues/1`, or to a bare host such as `example.com` on a line of its own, so a word like `README.md` in a sentence isn't taken for a link; GitHub and Jira issues get short labels like `org/repo#123` and `KEY-123`. To unlink, delete the line. Anything that isn't a link, such as `org/repo#123` on its own, is skipped and the bot tells only you which ones. A link with a user name and password in it, or a common credential parameter such as `?token=…` or `?key=…`, is skipped too, so it isn't shown to others; the bot tells you without repeating it. The bot can't spot every secret, such as one in the link's path, so check a link before you paste it. A link longer than 2,048 characters is skipped as well.
3. Tick **Notify** to have the bot post the newly added links in the thread. Leave it unticked if someone has already pasted the link there.

The bot's message in the thread then shows `🔗 Tracked in …` with the current links, and the ticket detail view in the UI shows them too. The **Issues from Tickets** tab on the home page, next to **Tickets**, which every user can open, shows for the period chosen at the top of the page (up to a year) how many issues and tickets were linked, a trend over time, and each issue with the tickets behind it, the teams that raised them and the teams they were escalated to, the issues shared by the most tickets first. One row of filters narrows the whole page. It starts on the team you view as in the sidebar, like **Tickets**, and shows every team's issues when you view as a support or leadership team. **Team** or **Escalated To** shows one team's issues, and searching for a ticket number shows the issues it is linked to and which other tickets share them, which helps size an incident. The filters are kept in the page's link, so you can share a filtered view, and the period can be up to a year. Different copies of one issue's URL count as one issue: for example, a link copied from a comment, with `#issuecomment-…` on the end, is saved as the plain issue link. Only links that someone adds this way are recorded: pasting an issue URL in the thread does not link it. Members of a team the ticket was escalated to can link issues as well.

Tenants can only open an issue if they have access to the tracker it lives in.

### Stale tickets

If an open ticket has had no activity for the configured period (default: 3 days), the bot marks it stale and sends a reminder in the thread. It will repeat that reminder daily until action is taken. You can clear stale status by updating the ticket in the UI.

---

## Managing tickets

The tickets table is on the home page (`/tickets` still redirects there). Click any ticket row to open the edit modal. As a support engineer you can change:

| Field | Options |
|---|---|
| **Status** | `Opened`, `Closed`, `Stale` |
| **Support engineer** | Any member of the support team (if assignment is enabled) |
| **Author's team** | The tenant team who raised the issue — the bot suggests teams based on the thread context |
| **Tags** | One or more tags from the configured tag registry (at least one required) |
| **Impact** | One of the configured impact levels (required) |

All four required fields (status, author's team, tags, impact) must be set before you can save. If you try to close a ticket that has unresolved escalations, the modal warns you — closing the ticket also closes all its escalations.

The "Open in Slack" button in the modal footer takes you directly to the original thread if you need more context before editing.

## Metrics dashboard

You have access to all analytics pages:

- **Stats** — the main dashboard with first-response and resolution SLA charts, weekly ticket counts, and escalation breakdowns by team, tag, and impact
- **SLA** — SLA percentile and distribution views
- **Health** — service health indicators

These pages are also accessible to leadership.

## Support Summary

The **Support Summary** page (`/summary`) replaced the Knowledge Gaps page — old `/knowledge-gaps` links redirect to it. It shows what tenants raised in a date window, and why. It appears in the sidebar only when the feature is enabled on your deployment, and only for support engineers and leadership.

Pick a window with the dropdown at the top right: **Last Week**, **Last 2 Weeks** (the default), **Last Month**, or **Custom** with a from/to date. Windows are whole days. The presets are the business period before the current one, never the one in progress: **Last Week** is Monday to Friday of the previous week, **Last 2 Weeks** runs from the Monday two weeks back to that same Friday, and **Last Month** is the previous calendar month. A custom range may span up to 92 days — about a quarter (the end date must not be before the start). The page then shows:

- A strip with the window and the number of **tickets raised** in it.
- **At a glance** — the LLM-written narrative for the window (hover a dotted-underlined phrase to see example tickets the model cited for it, at most five, with links to their Slack threads), followed by chips for the total raised, the top driver (with its share), top subject, top feature and top tenant team, and an **Awaiting classification** count if any tickets are not yet classified.
- Breakdown cards: **Top Support Areas** (by driver, with a stacked share bar), **Top categories**, **Top knowledge gaps** (categories of tickets whose driver is "Knowledge Gap"), **Top products** (only when product tags are configured), **Top Platform Features** and **Top Teams** (each team shows its top product). Every row has a count and share; click a row to expand its five most recent tickets, and click a ticket to open the usual edit modal.

The narrative has three states: **ready** (the text, with the model and generation time underneath), **generating** (a progress bar while threads are analysed, then "Writing the summary..."), or **unavailable** (an error message; the breakdowns still show).

There is no **Run Analysis** button any more. Opening the page classifies any closed-but-unclassified tickets in the window automatically, then writes the summary; the page keeps polling until it is ready. Results are cached per window (and per group) and regenerated only when the tickets shown change. If a window's **Awaiting classification** count never clears, see the [Support Summary runbook](../runbooks/support-summary.md#re-running-classification-by-hand) — a support engineer can re-run the classification through the API.

**View Prompts** (top right) opens a dialog with a dropdown showing the two prompts the page uses: **Ticket classification** (how each thread is sorted into driver, category and feature) and **Summary generation** (how the narrative is written). Both are read-only.

**Team groups.** When the deployment configures team groups (called **Team groups** by default; see [configuration](../../api/service/docs/configuration.md#team-groups)), a selector next to the window dropdown narrows the page — narrative, chips and every breakdown — to one group's tenant teams, and the strip above the cards names the group shown (hover for its teams). The choice is in the URL, so links can be shared. Opening a group classifies only that group's tickets; tickets another view already classified are not classified again. A group's totals leave out tickets with no team or marked "Not a Tenant", which is why they are lower than **All teams**. Correcting a ticket's **Author's team** moves it between groups, and the affected narratives are regenerated on their next visit.

## Documentation Analysis

The **Documentation Analysis** page (`/documentation-analysis`) shows whether the documentation answers what tenants asked. It sits under **Support Summary** in the sidebar, and appears only when the feature is enabled on your deployment, and only for support engineers and leadership. It uses the same window picker and default window (**Last 2 Weeks**) as the Support Summary, except that a custom range takes effect only when you select **Apply** (or press Enter) and cannot end after today (UTC).

Each closed ticket in the window gets one of four classifications:

- **Conflicts with support's answer** — the documentation and the answer support gave in the thread disagree. It does not say which one is wrong: the page may be out of date, or the answer may be. The ticket shows the quoted passage beside a summary of support's answer so you can judge.
- **Missing** — the documentation does not cover the question. The ticket says where the answer belongs: the page it should be added to, or a new page, with a suggested heading. It also names the closest pages, if any.
- **Correct** — the documentation answers the question. The ticket shows the page and the passage that answer it.
- **Not applicable** — not a question for the documentation, such as a request for a change to the platform.

The page then shows:

- A strip with the window, the number of closed tickets in it, and the documentation's current version (a commit, shortened) and when it was last refreshed. When some results were judged against an earlier version, it says how many.
- A count for each classification, the number **Not yet classified**, and how many of those failed to classify, including how many the model could not tell from the areas it was given (undetermined; with `routed`, the areas picked did not hold the answer).
- **Pages cited** (correct and conflicting tickets by the page they cite) and **Missing documentation by area**, each ranked by count. Expand a row to see its newest tickets. An area is a top-level directory of the documentation. A ticket counts under the area of one page: the page it cites, or for a missing ticket the page its answer belongs on. A missing ticket that needs a new page counts under the area of its closest page, which is where the documentation comes nearest to the question, not necessarily what the question is about. A ticket that names no page, such as a missing ticket with no close page, is under **No area**. When the installation narrows the documentation by area (the `routed` context mode), the areas picked for the ticket before it was classified count too: a ticket that names no page, or whose first page belongs to no area, counts under the first area picked, and the ticket's details list every area picked. A ticket for which no area was picked is listed under **No area picked**: it was judged from the index of the pages and the pages outside any area, without any area's pages being read, so a missing result there is worth a closer look.
- The counts for each area.
- Two tabs, **Tickets** and **Gaps**, each with its count. The open tab is kept in the link.
- Under **Gaps**, the missing and conflicting tickets grouped by the page that needs work, the gap with the most tickets first. A conflict counts against the page it cites, and a missing ticket against the page its answer should be added to. A page's conflicts and its missing answers are separate gaps, so a page can be listed twice. Missing tickets whose answer needs a page that does not exist yet are listed as **A new page**, one row for each area. Select a gap to see its tickets, each with its suggested heading and question, and **Older docs** when it was judged against an earlier version of the documentation, and select a ticket for its evidence. A gap holds only the tickets of the window shown, so widen the window to see how many tickets a page has gathered over time.
- Under **Tickets**, a table of the tickets, conflicts and missing documentation first, 15 to a page. Each row shows the classification, the question, the area, the tags, the page named and when the ticket was raised, and **Older docs** when the ticket was judged against an earlier version of the documentation. Use the **Classification**, **Area** and **Tag** filters to narrow it; the filters and the page are kept in the link. Select a row to see the evidence: the quoted passage, support's answer for a conflict, the page or pages named, the rationale and the documentation version the ticket was judged against, with **Open in Slack** and **View ticket**.

**Opening the page starts the work.** There is no run button: a visit, or choosing another window, classifies the window's tickets that have no result yet, in the background, and the page shows progress and fills in as results are saved. A custom range is only used once you select **Apply**, so editing its dates starts nothing. A large window fills in over time, because a daily limit caps how many tickets are classified in any 24 hours; open it again later to continue. Only one window is analysed at a time, so the page may say another window is being analysed and wait for it. If the page says the documentation could not be read, the LLM provider is failing or rejecting the requests, Slack is not returning threads, the daily limit is reached or the run failed, results already saved stay on the page; see the [Documentation Analysis runbook](../runbooks/documentation-analysis.md#run-states) for what each means.

**A result is not redone when the documentation changes.** Each ticket is judged once, against the documentation as it was then, and the ticket shows that version. A ticket stays **Missing** after its page is written; the table marks such tickets **Older docs** once the documentation has changed. Results are redone only when the analysis itself changes (its prompt or some of its settings); until a ticket has been redone it counts as not yet classified.

A ticket that could not be classified is tried again later, a few times at most; the runbook lists the reasons.

**Prompts** (top right) opens a dialog with the prompts the analysis uses. Pick one in the dropdown, edit its text and select **Save**. The new text is in use straight away: results made with the previous text are no longer shown, and once you close the dialog the page starts classifying the window's tickets again. Each save is a new version and earlier ones are kept; the [runbook](../runbooks/documentation-analysis.md#prompts) says how to go back to one. If someone else saved the same prompt while you were editing, yours is not saved: copy what you want to keep and load the latest version. As every save has the tickets classified again, each prompt can be saved only a few times in any 24 hours (five unless your operator changed it, counting everyone's saves); a save over the limit is refused and the dialog says when the next is possible.

## Escalations

You can view the full escalations list and its filters. To escalate a ticket, use the **Escalate** button on the bot's ticket message in the Slack thread — see [Escalating a ticket](#escalating-a-ticket) above.

## Tips for new support engineers

- Tag tickets accurately — tags feed the escalation trend charts and the products breakdown on the Support Summary, so they're more useful than they appear.
- Set "Author's team" before closing a ticket. The bot suggests likely teams based on the thread, but verify it — this field drives the per-team metrics.
- If a ticket has been sitting as "opened" for a while with no reply, mark it "stale" rather than leaving it open — it keeps the metrics honest.
- Check the Stats page weekly to spot patterns (recurring tags, teams with high escalation rates) that might warrant proactive docs or a retro.
