package com.coreeng.supportbot.testkit;

import lombok.Builder;
import lombok.Getter;
import org.jspecify.annotations.NonNull;

@Builder
@Getter
public class LinkIssuesButtonClick implements MessageButtonClick {
    @NonNull private final String triggerId;

    @NonNull private final Ticket ticket;

    @Override
    public String actionId() {
        return TicketMessage.LINK_ISSUES_BUTTON_ACTION_ID;
    }

    @Override
    public String privateMetadata() {
        return String.valueOf(ticket.id());
    }
}
