package com.coreeng.supportbot.escalation.handler;

import com.coreeng.supportbot.config.ConditionalOnEscalationAckEnabled;
import com.coreeng.supportbot.escalation.EscalationAckService;
import com.coreeng.supportbot.slack.MessageTs;
import com.coreeng.supportbot.slack.SlackEventHandler;
import com.coreeng.supportbot.slack.SlackTimestamps;
import com.slack.api.app_backend.events.payload.EventsApiPayload;
import com.slack.api.bolt.context.builtin.EventContext;
import com.slack.api.model.event.MessageFileShareEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** As {@link EscalationAckMessageHandler}, for a thread reply with a file attached, such as a screenshot. */
@Component
@ConditionalOnEscalationAckEnabled
@RequiredArgsConstructor
@Slf4j
public class EscalationAckFileShareHandler implements SlackEventHandler<MessageFileShareEvent> {
    private final EscalationAckService ackService;

    @Override
    public Class<MessageFileShareEvent> getEventClass() {
        return MessageFileShareEvent.class;
    }

    @Override
    public String metricLabel(String eventType) {
        return eventType + ":escalation_ack";
    }

    @Override
    public void apply(EventsApiPayload<MessageFileShareEvent> payload, EventContext context) {
        MessageFileShareEvent event = payload.getEvent();
        String threadTs = event.getThreadTs();
        if (threadTs == null
                || event.getTs() == null
                || threadTs.equals(event.getTs())
                || event.getUser() == null
                || Boolean.TRUE.equals(event.getDisplayAsBot())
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
                    .log("Could not record escalation acknowledgement from a thread reply with a file");
        }
    }
}
