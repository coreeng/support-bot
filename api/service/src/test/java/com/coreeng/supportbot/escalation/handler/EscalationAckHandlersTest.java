package com.coreeng.supportbot.escalation.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.coreeng.supportbot.escalation.EscalationAckService;
import com.coreeng.supportbot.slack.MessageTs;
import com.slack.api.app_backend.events.payload.MessageFileSharePayload;
import com.slack.api.app_backend.events.payload.MessagePayload;
import com.slack.api.app_backend.events.payload.MessageThreadBroadcastPayload;
import com.slack.api.app_backend.events.payload.ReactionAddedPayload;
import com.slack.api.bolt.context.builtin.EventContext;
import com.slack.api.model.event.MessageEvent;
import com.slack.api.model.event.MessageFileShareEvent;
import com.slack.api.model.event.MessageThreadBroadcastEvent;
import com.slack.api.model.event.ReactionAddedEvent;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class EscalationAckHandlersTest {
    private static final String CHANNEL = "C123";
    private static final String USER = "U123";
    private static final String THREAD = "978948000.000100";
    private static final String REPLY = "978948060.250000";

    @Mock
    private EscalationAckService ackService;

    private final EventContext context = mock(EventContext.class);

    @Test
    void eachHandlerReportsMetricsUnderItsOwnLabel() {
        // The ticket handlers for the same events keep the plain event type, so their success rate is unchanged.
        assertThat(new EscalationAckMessageHandler(ackService).metricLabel("message"))
                .isEqualTo("message:escalation_ack");
        assertThat(new EscalationAckBroadcastHandler(ackService).metricLabel("message"))
                .isEqualTo("message:escalation_ack");
        assertThat(new EscalationAckFileShareHandler(ackService).metricLabel("message"))
                .isEqualTo("message:escalation_ack");
        assertThat(new EscalationAckReactionHandler(ackService).metricLabel("reaction_added"))
                .isEqualTo("reaction_added:escalation_ack");
    }

    @Test
    void aThreadReplyIsRecordedAtItsOwnTimestamp() {
        new EscalationAckMessageHandler(ackService).apply(message(THREAD, REPLY, USER, null), context);

        verify(ackService)
                .recordReply(CHANNEL, MessageTs.of(THREAD), USER, Instant.ofEpochSecond(978948060, 250_000_000));
    }

    @Test
    void aTopLevelMessageIsIgnored() {
        EscalationAckMessageHandler handler = new EscalationAckMessageHandler(ackService);

        handler.apply(message(null, REPLY, USER, null), context);
        handler.apply(message(THREAD, THREAD, USER, null), context);

        verifyNoInteractions(ackService);
    }

    @Test
    void anAppsReplyIsIgnored() {
        new EscalationAckMessageHandler(ackService).apply(message(THREAD, REPLY, USER, "B123"), context);

        verifyNoInteractions(ackService);
    }

    @Test
    void aFailureIsContainedInTheHandler() {
        doThrow(new IllegalStateException("boom")).when(ackService).recordReply(any(), any(), any(), any());

        assertThatCode(() ->
                        new EscalationAckMessageHandler(ackService).apply(message(THREAD, REPLY, USER, null), context))
                .doesNotThrowAnyException();
    }

    @Test
    void aBroadcastThreadReplyIsRecorded() {
        MessageThreadBroadcastEvent event = new MessageThreadBroadcastEvent();
        event.setChannel(CHANNEL);
        event.setThreadTs(THREAD);
        event.setTs(REPLY);
        event.setUser(USER);
        MessageThreadBroadcastPayload payload = new MessageThreadBroadcastPayload();
        payload.setEvent(event);

        new EscalationAckBroadcastHandler(ackService).apply(payload, context);

        verify(ackService)
                .recordReply(CHANNEL, MessageTs.of(THREAD), USER, Instant.ofEpochSecond(978948060, 250_000_000));
    }

    @Test
    void aThreadReplyWithAFileIsRecorded() {
        new EscalationAckFileShareHandler(ackService).apply(fileShare(THREAD, REPLY, null), context);

        verify(ackService)
                .recordReply(CHANNEL, MessageTs.of(THREAD), USER, Instant.ofEpochSecond(978948060, 250_000_000));
    }

    @Test
    void aFileSharedOutsideAThreadOrAsABotIsIgnored() {
        EscalationAckFileShareHandler handler = new EscalationAckFileShareHandler(ackService);

        handler.apply(fileShare(null, REPLY, null), context);
        handler.apply(fileShare(THREAD, THREAD, null), context);
        handler.apply(fileShare(THREAD, REPLY, true), context);

        verifyNoInteractions(ackService);
    }

    @Test
    void aFileShareWithNoUserOrChannelIsIgnored() {
        EscalationAckFileShareHandler handler = new EscalationAckFileShareHandler(ackService);
        MessageFileSharePayload noUser = fileShare(THREAD, REPLY, null);
        noUser.getEvent().setUser(null);
        MessageFileSharePayload noChannel = fileShare(THREAD, REPLY, null);
        noChannel.getEvent().setChannel(null);

        handler.apply(noUser, context);
        handler.apply(noChannel, context);

        verifyNoInteractions(ackService);
    }

    @Test
    void aFailureFromAFileShareIsContainedInTheHandler() {
        doThrow(new IllegalStateException("boom")).when(ackService).recordReply(any(), any(), any(), any());

        assertThatCode(() ->
                        new EscalationAckFileShareHandler(ackService).apply(fileShare(THREAD, REPLY, null), context))
                .doesNotThrowAnyException();
    }

    @Test
    void aReactionOnAMessageIsRecordedAtTheEventTime() {
        new EscalationAckReactionHandler(ackService).apply(reaction("message"), context);

        verify(ackService).recordReaction(CHANNEL, MessageTs.of(THREAD), USER, Instant.ofEpochSecond(978948120, 0));
    }

    @Test
    void aReactionOnAFileIsIgnored() {
        new EscalationAckReactionHandler(ackService).apply(reaction("file"), context);

        verifyNoInteractions(ackService);
    }

    private static MessagePayload message(@Nullable String threadTs, String ts, String user, @Nullable String botId) {
        MessageEvent event = new MessageEvent();
        event.setChannel(CHANNEL);
        event.setThreadTs(threadTs);
        event.setTs(ts);
        event.setUser(user);
        event.setBotId(botId);
        MessagePayload payload = new MessagePayload();
        payload.setEvent(event);
        return payload;
    }

    private static MessageFileSharePayload fileShare(
            @Nullable String threadTs, String ts, @Nullable Boolean displayAsBot) {
        MessageFileShareEvent event = new MessageFileShareEvent();
        event.setChannel(CHANNEL);
        event.setThreadTs(threadTs);
        event.setTs(ts);
        event.setUser(USER);
        event.setDisplayAsBot(displayAsBot);
        MessageFileSharePayload payload = new MessageFileSharePayload();
        payload.setEvent(event);
        return payload;
    }

    private static ReactionAddedPayload reaction(String itemType) {
        ReactionAddedEvent.Item item = new ReactionAddedEvent.Item();
        item.setType(itemType);
        item.setChannel(CHANNEL);
        item.setTs(THREAD);
        ReactionAddedEvent event = new ReactionAddedEvent();
        event.setUser(USER);
        event.setReaction("eyes");
        event.setItem(item);
        event.setEventTs("978948120.000000");
        ReactionAddedPayload payload = new ReactionAddedPayload();
        payload.setEvent(event);
        return payload;
    }
}
