package com.coreeng.supportbot.escalation.handler;

import com.coreeng.supportbot.config.ConditionalOnEscalationAckEnabled;
import com.coreeng.supportbot.escalation.EscalationAckService;
import com.coreeng.supportbot.slack.MessageTs;
import com.coreeng.supportbot.slack.SlackEventHandler;
import com.coreeng.supportbot.slack.SlackTimestamps;
import com.slack.api.app_backend.events.payload.EventsApiPayload;
import com.slack.api.bolt.context.builtin.EventContext;
import com.slack.api.model.event.MessageEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Records a thread reply as the acknowledgement of the thread's escalations. It runs alongside the ticket handler for
 * the same event and never affects it.
 */
@Component
@ConditionalOnEscalationAckEnabled
@RequiredArgsConstructor
@Slf4j
public class EscalationAckMessageHandler implements SlackEventHandler<MessageEvent> {
    private final EscalationAckService ackService;

    @Override
    public Class<MessageEvent> getEventClass() {
        return MessageEvent.class;
    }

    @Override
    public String metricLabel(String eventType) {
        return eventType + ":escalation_ack";
    }

    @Override
    public void apply(EventsApiPayload<MessageEvent> payload, EventContext context) {
        MessageEvent event = payload.getEvent();
        String threadTs = event.getThreadTs();
        if (threadTs == null
                || event.getTs() == null
                || threadTs.equals(event.getTs())
                || event.getUser() == null
                || event.getBotId() != null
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
                    .log("Could not record escalation acknowledgement from a thread reply");
        }
    }
}
