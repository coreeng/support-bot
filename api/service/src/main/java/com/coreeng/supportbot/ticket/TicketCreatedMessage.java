package com.coreeng.supportbot.ticket;

import com.coreeng.supportbot.issuelink.IssueLink;
import com.google.common.collect.ImmutableList;
import java.time.Instant;

public record TicketCreatedMessage(
        TicketId ticketId, TicketStatus status, Instant statusChangedDate, ImmutableList<IssueLink> issueLinks) {
    public TicketCreatedMessage(TicketId ticketId, TicketStatus status, Instant statusChangedDate) {
        this(ticketId, status, statusChangedDate, ImmutableList.of());
    }
}
