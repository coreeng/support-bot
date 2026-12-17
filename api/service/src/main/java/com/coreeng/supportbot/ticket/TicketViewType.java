package com.coreeng.supportbot.ticket;

import java.util.regex.Pattern;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

@Getter
@RequiredArgsConstructor
public enum TicketViewType {
    summary("ticket-summary"),
    summaryConfirm("ticket-summary-confirm"),
    escalate("ticket-escalate"),
    linkIssues("ticket-link-issues");

    public static final Pattern NAME_PATTERN = Pattern.compile("^ticket-.*$");

    private final String callbackId;

    @Nullable public static TicketViewType fromCallbackIdOrNull(String callbackId) {
        for (TicketViewType value : values()) {
            if (value.callbackId.equals(callbackId)) {
                return value;
            }
        }
        return null;
    }
}
