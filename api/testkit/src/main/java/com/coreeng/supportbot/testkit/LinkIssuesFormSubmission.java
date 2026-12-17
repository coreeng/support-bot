package com.coreeng.supportbot.testkit;

import com.google.common.collect.ImmutableList;
import lombok.Builder;
import lombok.Getter;
import org.jspecify.annotations.NonNull;

@Builder
@Getter
public class LinkIssuesFormSubmission implements ViewSubmission {
    public static final String CALLBACK_ID = "ticket-link-issues";
    public static final String URLS_BLOCK_ID = "ticket-link-issues-urls";
    public static final String NOTIFY_BLOCK_ID = "ticket-link-issues-notify";

    @NonNull private final String triggerId;

    private final long ticketId;

    @NonNull private final Values values;

    @Builder
    @Getter
    public static class Values {
        @NonNull private final ImmutableList<String> urls;

        private final boolean notifyThread;
    }

    @Override
    public String callbackId() {
        return CALLBACK_ID;
    }

    @Override
    public String viewType() {
        return "modal";
    }

    @Override
    public String privateMetadata() {
        return String.valueOf(ticketId);
    }

    @Override
    public ImmutableList<Value> values() {
        // The modal reads its values by block id, so the blocks keep their real ids.
        return ImmutableList.of(
                new BlockValue(URLS_BLOCK_ID, new PlainTextValue(URLS_BLOCK_ID, String.join("\n", values.urls()))),
                new BlockValue(
                        NOTIFY_BLOCK_ID,
                        new CheckboxesValue(
                                NOTIFY_BLOCK_ID,
                                values.notifyThread() ? ImmutableList.of("notify") : ImmutableList.of())));
    }
}
