package com.coreeng.supportbot.slack;

import com.slack.api.app_backend.events.payload.EventsApiPayload;
import com.slack.api.bolt.context.builtin.EventContext;
import com.slack.api.methods.SlackApiException;
import com.slack.api.model.event.Event;
import java.io.IOException;

public interface SlackEventHandler<E extends Event> {
    Class<E> getEventClass();

    /**
     * The {@code handler} label for this handler's Slack notification metrics. Defaults to the event type; a handler
     * that runs alongside another one for the same event returns its own label, so each keeps its own success rate.
     */
    default String metricLabel(String eventType) {
        return eventType;
    }

    void apply(EventsApiPayload<E> event, EventContext context) throws IOException, SlackApiException;

    @SuppressWarnings("unchecked")
    default void applyUntyped(EventsApiPayload<? extends Event> event, EventContext context)
            throws IOException, SlackApiException {
        apply((EventsApiPayload<E>) event, context);
    }
}
