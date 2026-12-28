package com.coreeng.supportbot.escalation.handler;

import com.coreeng.supportbot.config.ConditionalOnEscalationAckEnabled;
import com.coreeng.supportbot.escalation.EscalationAckService;
import com.coreeng.supportbot.slack.MessageTs;
import com.coreeng.supportbot.slack.SlackEventHandler;
import com.coreeng.supportbot.slack.SlackTimestamps;
import com.slack.api.app_backend.events.payload.EventsApiPayload;
import com.slack.api.bolt.context.builtin.EventContext;
import com.slack.api.model.event.MessageThreadBroadcastEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** As {@link EscalationAckMessageHandler}, for a thread reply that was also sent to the channel. */
@Component
@ConditionalOnEscalationAckEnabled
@RequiredArgsConstructor
@Slf4j
public class EscalationAckBroadcastHandler implements SlackEventHandler<MessageThreadBroadcastEvent> {
    private final EscalationAckService ackService;

    @Override
    public Class<MessageThreadBroadcastEvent> getEventClass() {
        return MessageThreadBroadcastEvent.class;
    }

    @Override
    public String metricLabel(String eventType) {
        return eventType + ":escalation_ack";
    }

    @Override
    public void apply(EventsApiPayload<MessageThreadBroadcastEvent> payload, EventContext context) {
        MessageThreadBroadcastEvent event = payload.getEvent();
        String threadTs = event.getThreadTs();
        if (threadTs == null
                || event.getTs() == null
                || threadTs.equals(event.getTs())
                || event.getUser() == null
                || event.getChannel() == null) {
            return;
        }
        try {
            ackService.recordReply(
                    event.getChannel(),
                    MessageTs.of(threadTs),
                    event.getUser(),
                    SlackTimestamps.toInstant(event.getTs()));
        } catch (RuntimeException e) {
            log.atWarn()
                    .setCause(e)
                    .addKeyValue("channel", event.getChannel())
                    .addKeyValue("threadTs", threadTs)
                    .addKeyValue("ts", event.getTs())
                    .log("Could not record escalation acknowledgement from a broadcast thread reply");
        }
    }
}
