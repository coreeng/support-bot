package com.coreeng.supportbot.issuelink;

import com.coreeng.supportbot.ticket.TicketId;
import com.coreeng.supportbot.ticket.TicketStatus;
import com.google.common.collect.ImmutableList;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** One issue with every ticket linked to it. */
public record LinkedIssue(IssueLink issue, Instant lastLinkedAt, ImmutableList<LinkedTicket> tickets) {
    /** A ticket linked to the issue, when it was linked, and the teams it was escalated to, if any. */
    public record LinkedTicket(
            TicketId id,
            TicketStatus status,
            @Nullable String team,
            Instant linkedAt,
            ImmutableList<String> escalatedTo) {}
}
