# Runbook: Documentation Analysis

The Documentation Analysis page (`/documentation-analysis`) classifies a window's closed tickets
against the documentation with the LLM, in the background, while people use the page. Each ticket
is classified as `correct`, `missing`, `incorrect` (shown as "Conflicts with support's answer") or
`not_applicable`. The design is in [ADR-012](../adr/adr-012-documentation-gap-analysis.md); every
setting is in
[`api/service/docs/configuration.md`](../../api/service/docs/configuration.md#documentation-analysis).
What the page shows is in the user guides
([support engineer](../user-guides/role-support-engineer.md#documentation-analysis),
[leadership](../user-guides/role-leadership.md#documentation-analysis)).

## Enabling it

The feature is off by default. It needs all of these on the **API**:

1. An LLM provider: `LLM_PROVIDER` other than `none`
   (see [Analysis](../../api/service/docs/configuration.md#analysis-knowledge-gap-llm)).
2. `DOCUMENTATION_ANALYSIS_ENABLED=true`.
3. A documentation source. The only one is `github`, which is also the default of
   `DOCUMENTATION_ANALYSIS_SOURCE_TYPE`. Set:
   - `DOCUMENTATION_ANALYSIS_SOURCE_GITHUB_REPOSITORY` — `owner/name` of the documentation
     repository. Required.
   - `DOCUMENTATION_ANALYSIS_SOURCE_GITHUB_BRANCH` — default `main`.
   - `DOCUMENTATION_ANALYSIS_SOURCE_GITHUB_PATH` — the directory holding the documentation, default
     `docs`; empty or `.` for the repository root. Files with an extension in
     `documentation-analysis.source.github.file-extensions` (default `.md`, `.mdx`) are read.
4. GitHub credentials in `pr-review-tracking.github` (`GITHUB_TOKEN`, or the GitHub App settings),
   whether or not PR tracking is enabled. See [GitHub permission](#github-permission).

When it is enabled, startup fails with a message naming the setting if the source is unknown, the
repository or the GitHub credentials are missing, or a number or duration is not positive. With
the feature enabled, the sidebar shows **Documentation Analysis** under **Support Summary** to
leadership and support engineers. `GET /documentation-analysis/enabled` reports `true` only when
both the provider and the switch are on.

Migrations seed the documentation classification prompt (`analysis_prompt.type =
'documentation_classification'`: `V48` version 1, and `V52` the next version, which it puts in use)
and `V49` the routing prompt (`'documentation_routing'`, version 1, used only with
`context-mode: routed`, in use). Nothing needs to be run by hand. Both can be changed from the page
afterwards; see [Prompts](#prompts).

There is no scheduled job and no run button. Each visit to the page, each preset chosen on it, each
custom range applied with its **Apply** button, and each poll it makes while a run is active, may
start a run over the window shown. Editing the dates of a custom range asks for nothing until it is
applied, and a link with an incomplete custom range asks for nothing at all. Showing an open tab
again, or the network coming back, does not ask again. While a run is active the page polls every 3
seconds as long as the run moves; while it does not, the gap doubles up to 30 seconds, and after 40
minutes without progress the page stops polling until it is reloaded.

## GitHub permission

The feature needs **read access to the contents of the documentation repository, and nothing
more**. It makes two calls: it resolves the branch to its head commit, and downloads the repository
archive at that commit.

- **Fine-grained personal access token:** the documentation repository, with *Contents:
  Read-only*. GitHub adds *Metadata: Read-only* on its own.
- **GitHub App:** the same repository permission, *Contents: Read-only*, and the App installed on
  that repository.

The credentials are the ones PR tracking uses. If PR tracking is on, add the documentation
repository to what the token or App can read; it needs no other permission for this feature.

## Size, context and timeouts

`documentation-analysis.context-mode` (`DOCUMENTATION_ANALYSIS_CONTEXT_MODE`) sets how much
documentation the bot sends:

- **`whole`**, the default, sends the **whole documentation with every ticket**. Use it when the
  documentation fits in `target-input-tokens`.
- **`routed`** first makes a **routing call** for each ticket, given an index of the pages (path,
  and the title and description from each page's frontmatter) and the thread. It picks up to
  `routed.max-areas-per-ticket` (default `2`) areas, and only their pages, with the pages that
  belong to no area, are sent to the classification. With the GitHub source an area is a directory
  directly under `path`. Use it when the documentation does not fit in `target-input-tokens`. Each
  ticket then costs two calls, except a ticket the routing call finds is not a documentation
  question, which is saved as `not_applicable` after the routing call alone. A ticket that no
  area covers is classified against the pages that belong to no area; when the documentation has
  none, it is saved as `missing` after the routing call alone.

Three limits follow:

- **`target-input-tokens`** (`DOCUMENTATION_ANALYSIS_TARGET_INPUT_TOKENS`, default `150000`) is the
  size the bot aims to keep one classification call within: documentation, thread and prompt
  together. It is a target that keeps calls from growing too large to be answered well, not the
  model's limit, so it can sit well below the model's context window. Sizes are estimated at 3.5
  characters a token; this is an estimate, not the model's tokenizer.
  - With `whole`, when the documentation alone is over the target less 10,000 tokens, a fixed
    reserve kept for the thread and the prompt, every run stops as `source_unavailable` with a
    reason that names `documentation-analysis.target-input-tokens` and the estimated size. Switch to
    `routed`.
  - With `routed`, every run stops as `source_unavailable` when no page belongs to an area, or
    when the index, or the pages that belong to no area, are alone over the target less the same
    reserve. An area that, with those pages, is over that is logged when a run starts
    (`Area <name> is estimated at <n> tokens with the pages that belong to no area, ...`); its
    tickets fail with `area_too_large`. When the areas picked for a ticket do not fit together
    beside its thread, only the first is sent.
  - When one ticket's thread and the prompt leave too little of the target for the pages, that
    ticket fails with `context_too_large`, and is tried again after `failure-retry-delay`, as the
    documentation may have shrunk by then. A thread that, with the prompt, is over the target on its
    own is not tried again until a setting changes. The lists and tags around the pages are not
    counted, so a call can come out a little over the target.
    With `routed`, a long thread can fail with `area_too_large` instead, when the first area picked
    no longer fits beside it, and the routing call itself fails with `context_too_large` when the
    index, the thread and the routing prompt are over the target. Both are tried again in the same
    way, unless the thread and the prompt alone are over the target.
- **The model's context window.** `target-input-tokens` has to be below it, with room for the answer
  and for the gap between the estimate and the real token count. A call the model refuses as too long
  is a rejection, so a `target-input-tokens` above what the model accepts shows up as
  `provider_rejected` failures and, when five tickets in a row are rejected, a `provider_rejecting`
  stop.
- **Call timeout.** A call that carries the documentation takes far longer than a Support Summary
  call. `call-timeout` (`DOCUMENTATION_ANALYSIS_CALL_TIMEOUT`, default `5m`) bounds each
  classification call and, with `routed`, each routing call. It replaces the provider's own timeout
  (`AI_PROXY_TIMEOUT`, `ANTHROPIC_TIMEOUT`) for these calls only; the Support Summary and the
  analysis run keep theirs. The Vertex AI client takes no timeout, so with `LLM_PROVIDER=vertex` a
  call is not bounded. A timeout counts as a provider failure (see `provider_outage` under
  [Run states](#run-states)).

Changing `target-input-tokens`, the classification prompt, `context-mode`, a source setting that
changes what it returns (`source.type`, `repository`, `branch`, `path`, `file-extensions`), or,
with `routed`, the routing prompt or `routed.max-areas-per-ticket` makes every earlier result
stale: it is hidden and its ticket is classified again on the next visit to its window. So does a
release that changes what a result holds, which its notes say. A change to the documentation
itself does not: a result is kept, with the version it was made against,
until one of those settings changes.

### Tickets no area was picked for

With `routed`, when the routing call picks no area for a ticket, the ticket is judged from the
index and the pages that belong to no area alone: none of an area's pages is read. Its `missing`
result can be wrong when the page that answers the question has a poor title or description. The
page lists these tickets under **No area picked**, which with `whole` is called **No area** and
means something else: the ticket names no page, or only pages that belong to no area.

To find them in the database, take the current results only. Rows made under an earlier prompt,
setting or context mode stay in the table, and with `whole` a `missing` result with no area looks
the same. The newest row's `prompt_id` is the current one once a run has saved anything since the
last change of a prompt or setting:

```sql
SELECT ticket_id, question, doc_paths, rationale, analysed_at
FROM doc_analysis
WHERE classification = 'missing'
  AND product_areas = '{}'
  AND prompt_id = (SELECT prompt_id FROM doc_analysis
                   ORDER BY coalesce(analysed_at, failed_at) DESC LIMIT 1);
```

Many of them suggest the index does not describe the areas well: check the frontmatter titles and
descriptions of the pages that answer those questions.

### Gaps

The **Gaps** tab groups the window's `missing` and `incorrect` results by the page that needs
work. A page's conflicts and its missing answers are separate gaps, as they are different work, so
a page can be listed twice; the gap with the most tickets comes first. A gap is not stored and no
model call makes it: it is the results of one classification that name the same page, worked out
each time the page loads. So the same tickets always give the same gaps, whatever order their
windows were opened in.

- An `incorrect` result belongs to the page it cites (`doc_paths[1]`).
- A `missing` result belongs to its `gap_page`: the page the classification call said the answer
  should be added to. `gap_title` is the heading it suggested, shown beside the ticket.
- A `missing` result with no `gap_page` is taken to need a page that does not exist yet. These
  are grouped by area and shown as **A new page**. A `gap_page` the model made up is dropped and
  the ticket is listed here: the ticket does not fail. The API logs `Ticket <id> named a page that
  was not supplied as where its answer belongs` each time, so many of these lines say the prompt
  needs work.

A ticket with a `gap_page` counts under that page's area, not under the area of its closest page,
so the area views agree with the Gaps tab.

The classification prompt asks for both fields from the version `V52` seeds (Step 7). A prompt
without that step still works, but its `missing` results may come back with no `gap_page`, and are
then listed under **A new page**. A result saved without a model call, when the routing call picks
no area, is listed there too, though no model said it needs a new page.

To see the gaps across every window, current results only (see the query above for why):

```sql
SELECT classification,
       CASE WHEN classification = 'incorrect' THEN doc_paths[1] ELSE gap_page END AS page,
       CASE WHEN classification = 'missing' AND gap_page IS NULL THEN product_areas[1] END AS new_page_area,
       count(*) AS tickets
FROM doc_analysis
WHERE classification IN ('missing', 'incorrect')
  AND prompt_id = (SELECT prompt_id FROM doc_analysis
                   ORDER BY coalesce(analysed_at, failed_at) DESC LIMIT 1)
GROUP BY 1, 2, 3
ORDER BY tickets DESC;
```

A row with no page is the `missing` results that need a new page, by area. For a `missing` result
`doc_paths` holds its closest pages, which is not where its answer belongs.

## Prompts

The page's **Prompts** button opens a dialog that shows the prompts the analysis sends as it is
configured, and saves an edit of one as its next version: the classification prompt, and with
`context-mode: routed` the routing prompt too. Leadership and support engineers can both save:
the dialog has the page's roles.

- **A save takes effect at once and makes every earlier result stale**, as any change to a prompt
  does (see [Size, context and timeouts](#size-context-and-timeouts)). The page loads its window
  again when the dialog closes, which starts the run that classifies it under the new text.
  A run that is active during a save classifies its remaining tickets with the new text.
- **Saves are limited, because `max-tickets-per-day` does not limit what they cost.** That limit
  counts tickets, and a ticket classified again within the 24 hours counts once (see
  [Cost and rate limits](#cost-and-rate-limits)), so every save has the window's tickets classified
  again in full. `max-prompt-saves-per-day` (`DOCUMENTATION_ANALYSIS_MAX_PROMPT_SAVES_PER_DAY`,
  default `5`) therefore caps the versions of one prompt saved in any 24 hours, whoever saves them.
  A save over it is refused (`DOCUMENTATION_ANALYSIS_PROMPT_SAVE_LIMIT`, 429) and the dialog says
  when the next is possible. A version a migration seeded counts for its first 24 hours; moving
  `is_in_use` by hand, as below, does not count. A save does not record who made it.
- **Earlier versions are kept.** Each save adds a row to `analysis_prompt` with the next version
  number for its type and moves `is_in_use` to it. To go back, paste the earlier text into the
  dialog and save it, or move the flag by hand:

  ```sql
  BEGIN;
  UPDATE analysis_prompt SET is_in_use = FALSE WHERE type = 'documentation_classification';
  UPDATE analysis_prompt SET is_in_use = TRUE
  WHERE type = 'documentation_classification' AND version = 1;
  COMMIT;
  ```

- **Two people editing at once.** A save names the version it was written against. If someone
  else saved first, it is refused, and the dialog keeps the text and offers the latest version.
- **Limits.** A prompt must not be empty, hold a null character or be longer than 20,000
  characters, since it counts against `target-input-tokens` for every ticket. What it says is not
  checked: the classification prompt must still ask for the JSON answer the bot reads, or every
  ticket fails with `invalid_response`. In the routing prompt, `{{max_areas}}` is replaced with
  `routed.max-areas-per-ticket`.
- **A migration that seeds a new version** of either prompt must number it after the highest
  version already there (`SELECT max(version) + 1 ...`), not with a fixed number: saves from the
  page have taken the next ones.

## Cost and rate limits

- **Daily limit.** `max-tickets-per-day` (`DOCUMENTATION_ANALYSIS_MAX_TICKETS_PER_DAY`, default
  `500`) caps the distinct tickets attempted in any 24 hours, counted from the saved results and
  failed attempts, the tickets of a run the provider stopped included. A run stops on reaching it,
  and no run starts until older attempts fall out of the 24 hours. A large window therefore fills in
  over several days. The limit counts tickets, not calls, so it bounds spend only together with the
  retry limits: a ticket makes up to four calls in a run (the first and three retries after provider
  errors), and a run makes at most 10 retries in all, so a run makes at most one call per ticket
  plus 10. With `routed` the routing call adds one call per ticket, as retries reuse its answer once
  it has succeeded: up to five calls per ticket, and two per ticket plus 10 per run. A ticket
  attempted again within the 24 hours, after a prompt change or a failure, counts once. The calls
  made in a day can therefore exceed it, which is why saves of a prompt from the page have their
  own limit, `max-prompt-saves-per-day` (see [Prompts](#prompts)).
- **Two LLM jobs at once.** A documentation run has its own lock (`async_job` row
  `documentation-analysis`) and its own worker, so it can call the provider while a Support Summary
  refresh or a manual `POST /analysis/run` is also calling it. Within each run calls stay one at a
  time, `LLM_REQUEST_DELAY` apart. Check the provider's limits for two callers at once, and above
  all its **input tokens per minute**: with `whole` each documentation call is as large as the
  documentation. With `routed` a ticket makes up to two calls one after the other, the routing
  call and the classification, with no `LLM_REQUEST_DELAY` between them. A retry after the
  classification call failed reuses the ticket's routing answer and makes only the classification
  call again; a routing call that failed is made again.
- No cost or token figures have been measured for this feature yet. Watch the provider's usage
  after enabling it, and the bot's own counts (below).

## Comparing cost between modes

The API counts every model call documentation analysis makes, retried and failed calls included,
and the tokens the provider reports for each, labelled by `mode` (`whole` or `routed`). It
reports tokens, not money: multiply by the provider's prices yourself. A provider that returns no
token usage reports calls only. The metrics are listed in
[`api/service/docs/monitoring.md`](../../api/service/docs/monitoring.md#6-documentation-analysis-metrics).
Two things to know about what is counted:

- One count is one request to the provider. Documentation analysis calls through a client of its
  own that makes no retries; the run's own retries after provider errors (see **Daily limit**) are
  each counted as a call. A call that timed out reports no tokens, though the provider may still
  bill for it.
- Tokens come in three directions: `input`, `output` and `thinking`. The Gemini providers report a
  model's thinking apart from its output, and usually bill it at the output price, so add
  `thinking` to `output` when you price a mode. A provider that counts thinking inside its output
  reports no `thinking` tokens.

Results cannot hold a comparison: changing `context-mode` makes every earlier result stale, and
each ticket's row is overwritten when it is classified again. The counters survive a change of
mode, so run each mode for a period over a similar window, then compare the periods:

```promql
# Input tokens per analysed ticket, by mode
sum by (mode) (increase(supportbot_doc_analysis_tokens_total{direction="input"}[7d]))
  / sum by (mode) (increase(supportbot_doc_analysis_tickets_total{outcome!~"thread_fetch_failed|provider_error"}[7d]))

# Model calls per analysed ticket, by mode and call
sum by (mode, call) (increase(supportbot_doc_analysis_model_calls_total[7d]))
  / ignoring(call) group_left
    sum by (mode) (increase(supportbot_doc_analysis_tickets_total{outcome!~"thread_fetch_failed|provider_error"}[7d]))

# Share of tickets in each outcome, by mode
sum by (mode, outcome) (increase(supportbot_doc_analysis_tickets_total[7d]))
  / ignoring(outcome) group_left sum by (mode) (increase(supportbot_doc_analysis_tickets_total[7d]))

# Share of analysed tickets the routing call narrowed wrongly (undetermined)
sum (increase(supportbot_doc_analysis_undetermined_tickets_total{mode="routed"}[7d]))
  / sum (increase(supportbot_doc_analysis_tickets_total{mode="routed", outcome!~"thread_fetch_failed|provider_error"}[7d]))
```

Choose a range that covers one mode's period only, and `offset` to look back at an earlier one.
The ticket counts are analyses, not distinct tickets: a failed ticket counts again each time it is
tried. The per-ticket queries leave out the tickets whose thread Slack did not return, which made no
call, and those the provider failed on, which are tried again on a later run and would otherwise
count twice; their calls, and any tokens a routing call reported before the provider failed, stay
in the totals. A `failed` ticket may have made no call either, such as one with an empty thread.

The daily limit counts tickets, not calls (see **Daily limit**). To see spend it does not bound,
alert on the calls made in a day against a ceiling, for example:

```promql
# More calls in a day than the daily limit allows for (here the default max-tickets-per-day, 500)
sum (increase(supportbot_doc_analysis_model_calls_total{mode="whole"}[1d])) > 2 * 500
sum (increase(supportbot_doc_analysis_model_calls_total{mode="routed"}[1d])) > 3 * 500
```

A ticket takes about one call with `whole` and two with `routed`, plus the run's retries; the
factors of 2 and 3 leave room for those and for tickets analysed again after a prompt or setting
change. Use your own `max-tickets-per-day`.

Each ticket also logs one line at `INFO` when its analysis ends, with no thread or page text:

```
Documentation analysis of ticket 42 ended: mode=routed outcome=correct pages_sent=12 estimated_tokens=48210 model_calls=2 input_tokens=51034 output_tokens=412 thinking_tokens=2890
```

`input_tokens`, `output_tokens` and `thinking_tokens` are the provider's counts summed over all the
ticket's calls, the routing call and retries included. `pages_sent` and `estimated_tokens` describe the last
classification call, `0` when none was made; `estimated_tokens` is the bot's estimate of that call's
input at 3.5 characters a token. For a ticket with `model_calls=1`, comparing it with
`input_tokens` shows how far the estimate is from the model's tokenizer. With `routed`,
`input_tokens` also holds the routing call's input, so the two cannot be compared. A ticket whose
analysis was cut short, by a shutdown or an error that stopped the run, logs `outcome=cut_short` and
is not counted as a ticket.

## Run states

The page shows the state of the run for its window. The state is held in memory, so a restart
clears it. A stop is shown only while the window has a ticket without a current result; once each
has one, the page shows `idle`.

| State | What it means | What to do |
|---|---|---|
| `running` | A run is classifying this window. The page shows `done` of `total` (`total` is 0 until the run has counted the due tickets) and polls (see [Enabling it](#enabling-it) for how often). | Nothing. |
| `busy` | A run is active for another window, or on another instance. Only one runs at a time. The page shows that run's progress when this instance holds it, and polls; this window's run starts on a poll after the other ends. | Nothing. A `busy` state with no progress that never clears means an `async_job` row named `documentation-analysis` held by another instance; the chart runs one API replica. The page stops polling after 40 minutes without progress and says so. |
| `idle` | No ticket of the window is due: each has a current result, failed too recently, is out of attempts, or failed in a way another try cannot help. | Nothing. Check the [failed tickets](#failure-reason-codes) if the "Not yet classified" count stays above zero. |
| `source_unavailable` | The run could not open the documentation; the page shows the reason. No ticket is classified, and no run starts before the time shown (`run-retry-delay`, default `15m`). | See [A failed fetch](#a-failed-fetch). To try again sooner, restart the API. |
| `provider_outage` | Five tickets in a row failed at the provider or were rejected by it, not all of them rejected. The run stopped and no run starts before the time shown (`run-retry-delay`, default `15m`). | Check the provider's status, quota and the timeouts above. The five failures are kept, so they count towards `max-tickets-per-day` and wait `failure-retry-delay`, but each ticket gets back the attempt the stop cost it (down to one), so a provider outage never uses up a ticket's `max-attempts`. |
| `provider_rejecting` | Five tickets in a row were rejected by the provider (`provider_rejected`): it refused the requests themselves, rather than failing to answer. The run stopped and no run starts before the time shown (`run-retry-delay`, default `15m`). | Waiting does not clear this. Fix the model, any gateway in front of it, or the setting it refuses: the model must accept structured (JSON schema) output, and `target-input-tokens` must fit its context window. The API logs `The provider rejected the classification call on ticket <id>` with the provider's answer. The five failures are kept and get back their attempts, as for `provider_outage`. |
| `slack_outage` | A Slack outage kept the run from fetching a ticket's thread: Slack gave no answer, kept rate limiting, failed, or refused the bot's token or a scope. Three such tickets in a row stop the run; fewer let it finish the rest. Either way no run starts before the time shown (`run-retry-delay`, default `15m`). | Check Slack's status and the bot's token and scopes. The API logs `Could not fetch the thread of ticket <id>` with the cause. Nothing is recorded against those tickets, so they are tried again on the next run. |
| `daily_limit_reached` | The run stopped at `max-tickets-per-day`, or none could start because the limit is reached. | Wait, or raise the limit. |
| `failed` | The run ended on an unexpected error. The API logs `Documentation analysis for <from>..<to> failed` with the cause. No run starts before the time shown (`run-retry-delay`, default `15m`). | Fix the cause. A visit after that time starts a new run. |
| `no_prompt` | No documentation classification prompt is in use, or, with `context-mode: routed`, no routing prompt, so nothing can be classified. Every ticket counts as not yet classified. | Save one from the page's **Prompts** dialog, which shows the prompt as empty, or put an earlier version back in use (below). |

To put the documentation classification prompt back in use:

```sql
UPDATE analysis_prompt SET is_in_use = TRUE
WHERE type = 'documentation_classification'
  AND version = (SELECT max(version) FROM analysis_prompt WHERE type = 'documentation_classification');
```

The routing prompt is put back the same way, with `type = 'documentation_routing'`.

A run interrupted by a restart keeps its `async_job` row and resumes at startup. Tickets already
saved are not classified again.

## Failure reason codes

A ticket that cannot be classified keeps a failed attempt in `doc_analysis` (`failure_reason`,
`failed_at`, `attempts`, `retryable`) and counts as failed on the page. The API logs
`Ticket <id> failed documentation classification: <code> (attempt <n>)`, except for `provider_error`,
where it logs `The provider failed on ticket <id>; retrying in <wait>` before each retry. A failed ticket is tried
again once `failure-retry-delay` (default `24h`) has passed, up to `max-attempts` (default `3`)
attempts; after that it waits until the prompt or a setting above changes. A failure with
`retryable` false, such as `empty_thread` or a thread over the target on its own, waits for that change after its first attempt,
whatever `max-attempts` is.

```sql
SELECT failure_reason, retryable, count(*) FROM doc_analysis WHERE failed_at IS NOT NULL
GROUP BY failure_reason, retryable;
```

| Code | What it means | What to do |
|---|---|---|
| `provider_error` | The provider call failed after three retries (waits of 5, 20 and 60 seconds): a rate limit, a timeout, a server, network or authentication error. A run makes at most 10 retries in all; after those, a failed call is recorded at once, and the API logs `The provider failed on ticket <id>; not retried, as this run has made its 10 retries`. | Check the timeouts and rate limits above. Five tickets in a row failing stop the run as a provider outage. Retried. |
| `provider_rejected` | The provider rejected the ticket's request rather than failing to answer it: for example it is over the model's real context window, the response format is refused or a content filter blocks it. Not retried within the run. The API logs `The provider rejected the classification call on ticket <id>`. | Retried after `failure-retry-delay`. Many of them point at the model or a gateway in front of it; five tickets in a row stop the run as `provider_rejecting`. |
| `invalid_response` | The model answered, but the answer could not be read or broke the contract: a classification outside the four, no question, not exactly one page or no quote where one is required, a quote under 20 or over 200 characters, no summary of support's answer for a conflict. With `routed`, also a routing answer without a question or reason, or with more areas than `routed.max-areas-per-ticket`. | Occasional ones are expected and are retried. Many suggest the model is unsuited, or that its output is cut off (on Anthropic, check `ANTHROPIC_MAX_TOKENS`). |
| `quote_not_found` | A `correct` or `incorrect` answer quoted a passage that is not in the page it cites. | None; retried. This keeps unsupported verdicts off the page. |
| `unknown_page` | The answer named a page it was not given. For `missing`, only the first three pages it names are kept and checked. | None; retried. |
| `no_support_answer` | The answer was `incorrect`, but the thread has no message from a support engineer to conflict with. | None; retried. |
| `undetermined` | The model said the page that would settle the question may be in an area it was not given. With `routed`, this means the narrowing missed: the areas the routing call picked, if any, do not hold the answer, and another area may. With `context-mode` set to `whole` it is given every page, so this should not appear. | None; retried, and the routing call may pick another area. It is not a fifth classification. The page counts them among the failed tickets, and the API counts them in `supportbot_doc_analysis_undetermined_tickets_total` (see [Comparing cost between modes](#comparing-cost-between-modes)). Many of them suggest the index does not describe the areas well: check the pages' frontmatter titles and descriptions. |
| `context_too_large` | The thread, the prompt and the pages for the ticket are over `target-input-tokens`. A thread that is too long on its own fails this way too, and so, with `routed`, does a ticket whose index, thread and routing prompt are over the target. | When the pages, or with `routed` the index, take it over the target, retried after `failure-retry-delay`, as the documentation may have shrunk by then. When the thread and the prompt alone are over the target, not retried until a setting changes. See [Size, context and timeouts](#size-context-and-timeouts). |
| `unknown_area` | With `routed`: the routing call picked an area the documentation does not have. | None; retried. |
| `area_too_large` | With `routed`: the first area picked, with the pages that belong to no area, is over what the ticket may be sent once its thread and the prompt are counted. | Retried after `failure-retry-delay`, as for `context_too_large`, since the area may have been split or shrunk by then. If it keeps failing, split the area into smaller ones, or raise `target-input-tokens` if the model allows it. |
| `thread_unavailable` | The thread could not be fetched for a reason taken to be about the ticket: Slack answered `thread_not_found`, `channel_not_found`, `not_in_channel` or anything else that is not an outage. The API logs `The thread of ticket <id> could not be read` with the cause. A Slack outage records nothing (see `slack_outage` under [Run states](#run-states)). | Check that the bot is in the channel and the thread still exists. Retried. |
| `empty_thread` | The thread was fetched and holds no text to classify. | Not retried until the prompt or a setting changes. |
| `source_error` | The documentation source failed on this ticket. | Check the API log at the time of the failure. |

## A failed fetch

The source keeps a copy of the documentation under `copy-location` (default
`/tmp/documentation-analysis`) and fetches it again when a run starts and the copy is older than
`max-copy-age` (default `24h`). When the branch head has not moved, it only records the new fetch
time. The page shows the version (the commit, shortened) and when it was last refreshed. A new pod
starts with no copy, so its first run fetches one.

A failed fetch is logged as a warning, with the GitHub or archive error as its cause:

- **With an earlier copy held:**
  `Could not refresh the documentation from <owner/name>; using the copy of commit <sha> fetched at <time>`.
  The run goes on with the old copy, and the page keeps showing the old version and refresh time.
  It tries again on the next run.
- **With no copy held:** `Could not fetch the documentation from <owner/name>; no copy is held`.
  The run stops as `source_unavailable`, and the page shows *The documentation could not be fetched
  from GitHub, and no earlier copy is held.*

Common causes, in the log's cause:

- a 401, 403 or 404 from GitHub: the credentials cannot read the repository, or the repository or
  branch name is wrong (see [GitHub permission](#github-permission));
- `the documentation has more files than max-files allows (<n>)` or
  `the documentation is larger than max-copy-size`: raise `max-files` (default `5000`) or
  `max-copy-size` (default `50MB`), or narrow `path`;
- a write error under `copy-location`: the pod's `/tmp` is full or not writable.

The run also stops as `source_unavailable` when the copy is fetched but cannot be used:

- *The documentation holds no pages: no file under the configured path has a configured
  extension.* Check `path` and `file-extensions`.
- *The documentation holds no pages: every file under the configured path that has a configured
  extension was left out because of its name.* Rename the files in the documentation repository;
  the paragraph below says which names are left out.
- *The copy of the documentation could not be read.* The copy on disk is damaged. When its
  directory is gone, the next run fetches a fresh copy by itself. If the message stays, delete the
  contents of `copy-location` and restart the API.
- *The documentation is estimated at N tokens, more than documentation-analysis.target-input-tokens
  ...* See [Size, context and timeouts](#size-context-and-timeouts).
- With `routed`: *The documentation has no areas ...* With the GitHub source, move the pages into
  directories under `path`, one for each area, or use `whole`.
- With `routed`: *The pages that belong to no area are estimated at N tokens ...* With the GitHub
  source, move some of the pages directly in `path` into areas.

With `routed`, a page whose frontmatter is not valid YAML is listed in the index by its first
heading instead, with the warning
`Indexed N documentation pages by their first heading: their frontmatter is not valid YAML`.

A file is left out when its path holds a quote, an angle bracket or a control character, or when
its directory directly under the configured path has a blank name. The API logs a warning that
starts `Left out N documentation files`.
