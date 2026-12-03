package com.coreeng.supportbot.escalation;

import com.coreeng.supportbot.slack.MessageTs;
import com.google.common.collect.ImmutableList;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** Reads and records when the escalated team first responded to a manual escalation. */
public interface EscalationAckRepository {

    /** Open, manual, tracked, not yet acknowledged escalations raised in the given thread. */
    ImmutableList<AckCandidate> findAckableInThread(String channelId, MessageTs threadTs);

    /**
     * Open, manual, tracked, not yet acknowledged escalations whose thread root or escalation notice is the given
     * message.
     */
    ImmutableList<AckCandidate> findAckableByMessage(String channelId, MessageTs messageTs);

    /**
     * Records the acknowledgement unless an earlier one is already recorded.
     *
     * @return true if the row changed
     */
    boolean markAcknowledged(EscalationId id, Instant at);

    /** An escalation that a reply or reaction from its team could acknowledge. */
    record AckCandidate(
            EscalationId id,
            String team,
            String channelId,
            MessageTs threadTs,
            @Nullable MessageTs createdMessageTs,
            Instant openedAt) {}
}
