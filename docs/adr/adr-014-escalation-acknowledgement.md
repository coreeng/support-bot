# ADR: Escalation acknowledgement

**Status:** Proposed

## Context

The escalation dashboard shows how long tickets wait before they are escalated and how long escalations take to
resolve. It cannot show the stage in between: how long an escalated team takes to respond. A slow response and slow
work look the same in the resolution time, so the panels can't say which one to act on.

Slack already sends the bot every thread reply and reaction in the channels it monitors, and the bot already maps a
Slack user to platform teams for PR tracking. What was missing was a record of the first response.

## Decision

Record the escalated team's first response to each manual escalation, then show it on the dashboard.

- **What counts as an acknowledgement:** a thread reply, or a reaction on the thread root or on the escalation
  notice, from a member of the platform team whose code is the escalation's team. Membership is resolved the same way
  as PR tracking does it: Slack user, then email, then platform teams. Escalation team codes are already checked
  against platform team codes at startup.
- **Manual escalations only, for now.** The bot escalates when a PR review breaches its SLA. Its time before
  escalating is set by the SLA rather than a person's judgement, and a response to it may happen on the PR rather than
  in Slack, so mixing the two would blur both measures. Bot escalations still count towards the rate, topics and
  resolution panels.
- **A response only counts while the escalation is open,** and only if it came after the escalation opened.
- **Stored on the escalation row** (`acknowledged_at`), not as an `escalation_log` event, because an escalation's
  opened and resolved times are read from its first and last log rows. `aggregated_escalation_data` gains `source`,
  `ack_ts` and `ack_tracked`, appended so the existing columns are unchanged.
- **Additive capture.** New Slack event handlers sit beside the ticket handlers. Each event's handlers already run
  separately, and the new ones catch and log their own failures, so ticket handling is unaffected either way.
- **No backfill.** Acknowledgements are recorded for escalations opened from deployment onwards. Slack's thread history
  has replies but no reaction times, and a reaction counts as an acknowledgement, so a backfill from replies would
  record a later response than the real one, or none, whenever the first response was a reaction. Escalations that
  already exist are marked as not tracked (`ack_tracked`) for the same reason: their first response may predate
  capture. Starting empty is more honest than starting wrong.

### Dashboard

All of these cover manual escalations opened in the selected window, measured in business time as the other
escalation panels are.

- **Escalation journey:** a row of tiles read left to right: escalation rate, time to escalate, time to acknowledge
  (with the share acknowledged), and acknowledged to resolved. Each time shows P50, with P90 underneath. Each step
  uses only the escalations where both of its ends exist, so the steps are not meant to add up.
- **Escalations by Receiving Team** gains the share acknowledged and the time to acknowledge (P50 and P90) per team.

### Receiving-team filter

The Escalation section can be narrowed to one receiving team, so a team sees its own numbers rather than everyone's.

- **Escalation panels** (time to escalate, time to acknowledge, acknowledged to resolved, receiving-team table,
  topics) keep only that team's escalations.
- **Ticket panels** (escalation rate, rate over time, rate by requesting team) keep the same ticket cohort, but
  "escalated" means escalated to that team.
- **Escalated vs not** compares tickets escalated to that team with tickets never escalated; tickets escalated only to
  other teams are left out of both groups.
- The team must be a configured escalation team code; anything else is rejected.

## Consequences

### Positive

- ✅ The dashboard can tell a slow response apart from slow work, per receiving team.
- ✅ No Slack app change: reply and reaction events are already delivered.
- ✅ Fails safe: if capture fails for an event, the escalation simply stays unacknowledged, and the ticket flow is
  untouched.

### Negative

- ⚠️ **No history.** Manual escalations opened before deployment are left out of the ack panels, so a date range
  reaching back before it covers fewer escalations there than in the other panels.
- ⚠️ **A response from a team member isn't always an acknowledgement**, for example a reply aimed at someone else in
  the thread. The rule favours being simple and predictable over guessing intent.
- ⚠️ **The last stage ends where escalations end today.** Until escalation resolve times are written at the ticket's
  last activity, acknowledged-to-resolved uses the same end-of-escalation rule as the other panels.
- ⚠️ **One extra database lookup per thread reply or reaction** in a monitored channel, as ticket handling already
  does for replies. It only matches open, unacknowledged manual escalations, so once an escalation is acknowledged or
  resolved, later messages in its thread find nothing and no further work is done.
