# ADR: Escalation acknowledgement

**Status:** Proposed
**Amended:** 2026-12-16 — The membership check (in the platform team with the escalation team's code, or in the Slack group the escalation mentions) also decides who outside support may link a ticket to issues with **Link Issues**: members of any team the ticket has been escalated to, whether that escalation is open or resolved. Escalations the bot raises itself for tracked pull requests count too. Every other ticket action stays support-only. Someone who leaves a team keeps the right for a while: the Slack group's members are cached until the cache refreshes, and platform-team membership is read when the service starts, so it changes at the next restart. Linking records only that and when a ticket was linked, never who linked it.
**Amended:** 2026-12-22 — Capture is now off by default and turned on with a setting; see [Switching it on](#switching-it-on).

## Context

The escalation dashboard shows how long tickets wait before they are escalated and how long escalations take to
resolve. It cannot show the stage in between: how long an escalated team takes to respond. A slow response and slow
work look the same in the resolution time, so the panels can't say which one to act on.

Slack already sends the bot every thread reply and reaction in the channels it monitors, and the bot can already tell
which platform teams a Slack user belongs to. What was missing was a record of the first response.

## Decision

Record the escalated team's first response to each manual escalation, then show it on the dashboard.

- **What counts as an acknowledgement:** a thread reply, or a reaction on the thread or on the escalation notice, from
  a member of the team the ticket was escalated to.
- **A member is someone in the platform team with the same code as the escalation team, or in the Slack group the
  escalation mentions.** The mentioned group is who is asked to respond, and it works whether or not the escalation
  team is also a platform team. Its members are cached for 15 minutes, so a team's group costs at most one Slack call
  in that time.
- **Manual escalations only, for now.** The bot escalates when a PR review breaches its SLA. Its time before
  escalating is set by the SLA rather than a person's judgement, and a response to it may happen on the PR rather than
  in Slack, so mixing the two would blur both measures. Bot escalations still count everywhere else on the dashboard.
- **A response only counts while the escalation is open,** and only if it came after the escalation opened.
- **Only the time is recorded, not who responded.** The dashboard needs to know that and when a team responded, not
  which person did.
- **Additive capture.** Recording acknowledgements sits beside ticket handling and cannot affect it: a failure is
  logged and the escalation simply stays unacknowledged.
- **No backfill.** Slack's history has replies but no reaction times, and a reaction counts as an acknowledgement, so a
  backfill would record a later response than the real one, or none, whenever the first response was a reaction.
  Escalations opened before capture started are left out of the acknowledgement figures for the same reason. Starting
  empty is more honest than starting wrong.

### Dashboard

The escalation dashboard shows how long the escalated team takes to acknowledge, and how long from acknowledgement to
resolution, alongside the existing escalation measures. These cover manual escalations only and use business time, as
the other escalation panels do.

The escalation dashboard can also be narrowed to one receiving team, so a team sees its own numbers rather than
everyone's. Ticket-level measures, such as the escalation rate, then count a ticket as escalated only if it went to
that team.

### Switching it on

Capture is off by default and turned on with `escalation-acknowledgement.enabled`
(`ESCALATION_ACKNOWLEDGEMENT_ENABLED`). The setting is read at startup, so a change needs an API restart. While it is
off:

- no reply or reaction is recorded as an acknowledgement;
- new escalations are stored as not tracked, by the same rule as those opened before capture existed, and stay that way
  once it is turned on: their first response may already have come;
- the dashboard hides the acknowledgement tiles and columns, and the acknowledgement endpoint answers 404.

The rest of the escalation dashboard, and the escalated-team membership check other features share, work either way.

## Consequences

### Positive

- ✅ The dashboard can tell a slow response apart from slow work, per receiving team.
- ✅ No Slack app change: reply and reaction events are already delivered.
- ✅ Fails safe: if capture fails for an event, the escalation simply stays unacknowledged, and the ticket flow is
  untouched.

### Negative

- ⚠️ **No history.** Manual escalations opened while capture is off, including before it is first turned on, are left out
  of the acknowledgement figures, so a date range that includes such a time covers fewer escalations there than
  elsewhere on the dashboard.
- ⚠️ **Turning it off and on again leaves a gap.** Escalations opened while it was on stay tracked after it is turned
  off. Responses during the gap are missed, so a later one can be recorded as the first, and an escalation resolved in
  the gap counts as resolved without an acknowledgement. Before turning it back on, set `ack_tracked` to false on the
  manual escalations that were open and unacknowledged when it was turned off: those still open, and those resolved
  since. Leave the ones resolved before then, whose figures are complete.
- ⚠️ **A response from a team member isn't always an acknowledgement**, for example a reply aimed at someone else in
  the thread. The rule favours being simple and predictable over guessing intent.
- ⚠️ **The last stage ends where escalations end today.** Acknowledged-to-resolved uses the same end-of-escalation rule
  as the other escalation panels, so it improves when that rule does. An escalation never ends before its
  acknowledgement: a reaction is not a thread message, so it does not move the ticket's last interaction.
- ⚠️ **A little extra work per thread reply or reaction** in a monitored channel, to check for an open, unacknowledged
  manual escalation. Once an escalation is acknowledged or resolved, later messages in its thread find nothing.
