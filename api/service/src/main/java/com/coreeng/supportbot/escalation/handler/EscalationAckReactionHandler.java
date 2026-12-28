package com.coreeng.supportbot.escalation.handler;

import com.coreeng.supportbot.config.ConditionalOnEscalationAckEnabled;
import com.coreeng.supportbot.escalation.EscalationAckService;
import com.coreeng.supportbot.slack.MessageTs;
import com.coreeng.supportbot.slack.SlackEventHandler;
import com.coreeng.supportbot.slack.SlackTimestamps;
import com.slack.api.app_backend.events.payload.EventsApiPayload;
import com.slack.api.bolt.context.builtin.EventContext;
import com.slack.api.model.event.ReactionAddedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Records a reaction on an escalated thread's root or its escalation notice as the acknowledgement. It runs alongside
 * the ticket reaction handler for the same event and never affects it.
 */
@Component
@ConditionalOnEscalationAckEnabled
@RequiredArgsConstructor
@Slf4j
public class EscalationAckReactionHandler implements SlackEventHandler<ReactionAddedEvent> {
    private static final String MESSAGE_ITEM = "message";

    private final EscalationAckService ackService;

    @Override
    public Class<ReactionAddedEvent> getEventClass() {
        return ReactionAddedEvent.class;
    }

    @Override
    public String metricLabel(String eventType) {
        return eventType + ":escalation_ack";
    }

    @Override
    public void apply(EventsApiPayload<ReactionAddedEvent> payload, EventContext context) {
        ReactionAddedEvent event = payload.getEvent();
        ReactionAddedEvent.Item item = event.getItem();
        if (item == null
                || !MESSAGE_ITEM.equals(item.getType())
                || item.getChannel() == null
                || item.getTs() == null
                || event.getUser() == null
                || event.getEventTs() == null) {
            return;
        }
        try {
            ackService.recordReaction(
                    item.getChannel(),
                    MessageTs.of(item.getTs()),
                    event.getUser(),
                    SlackTimestamps.toInstant(event.getEventTs()));
        } catch (RuntimeException e) {
            log.atWarn()
                    .setCause(e)
                    .addKeyValue("channel", item.getChannel())
                    .addKeyValue("ts", item.getTs())
                    .log("Could not record escalation acknowledgement from a reaction");
        }
    }
}
