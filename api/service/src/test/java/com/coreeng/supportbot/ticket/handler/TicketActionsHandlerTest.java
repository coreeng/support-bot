package com.coreeng.supportbot.ticket.handler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.*;

import com.coreeng.supportbot.issuelink.IssueLinkService;
import com.coreeng.supportbot.issuelink.IssueLinksViewMapper;
import com.coreeng.supportbot.rbac.RbacRestrictionMessage;
import com.coreeng.supportbot.rbac.RbacService;
import com.coreeng.supportbot.slack.SlackId;
import com.coreeng.supportbot.slack.client.SlackClient;
import com.coreeng.supportbot.slack.client.SlackPostEphemeralMessageRequest;
import com.coreeng.supportbot.ticket.EscalateViewMapper;
import com.coreeng.supportbot.ticket.TicketId;
import com.coreeng.supportbot.ticket.TicketOperation;
import com.coreeng.supportbot.ticket.TicketSummaryService;
import com.coreeng.supportbot.ticket.TicketSummaryViewMapper;
import com.coreeng.supportbot.ticket.TicketViewType;
import com.google.common.collect.ImmutableList;
import com.slack.api.app_backend.interactive_components.payload.BlockActionPayload;
import com.slack.api.bolt.context.builtin.ActionContext;
import com.slack.api.bolt.request.builtin.BlockActionRequest;
import com.slack.api.methods.request.views.ViewsOpenRequest;
import com.slack.api.model.Message;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TicketActionsHandlerTest {
    @Mock
    private TicketSummaryViewMapper summaryViewMapper;

    @Mock
    private EscalateViewMapper escalateViewMapper;

    @Mock
    private SlackClient slackClient;

    @Mock
    private TicketSummaryService ticketSummaryService;

    @Mock
    private RbacService rbacService;

    @Mock
    private IssueLinkService issueLinkService;

    private TicketActionsHandler handler;

    @BeforeEach
    void setUp() {
        handler = new TicketActionsHandler(
                summaryViewMapper,
                escalateViewMapper,
                slackClient,
                ticketSummaryService,
                rbacService,
                issueLinkService,
                new IssueLinksViewMapper());
    }

    @Test
    void whenUserIsNotSupport_sendsRestrictionMessage() {
        // given
        String userId = "U123456";
        String channelId = "C123456";
        String threadTs = "1234567890.123456";

        BlockActionPayload.Channel channel = new BlockActionPayload.Channel();
        channel.setId(channelId);
        Message message = new Message();
        message.setThreadTs(threadTs);

        ActionContext context = mock(ActionContext.class);
        BlockActionRequest request = mock(BlockActionRequest.class);
        BlockActionPayload payload =
                BlockActionPayload.builder().channel(channel).message(message).build();

        when(rbacService.isSupportBySlackId(SlackId.user(userId))).thenReturn(false);
        when(context.getRequestUserId()).thenReturn(userId);
        when(request.getPayload()).thenReturn(payload);

        // when
        handler.apply(request, context);

        // then
        verify(rbacService).isSupportBySlackId(SlackId.user(userId));

        ArgumentCaptor<SlackPostEphemeralMessageRequest> messageRequestCaptor = ArgumentCaptor.captor();
        verify(slackClient).postEphemeralMessage(messageRequestCaptor.capture());

        SlackPostEphemeralMessageRequest messagePostRequest = messageRequestCaptor.getValue();
        assertEquals(userId, messagePostRequest.userId());
        assertEquals(channelId, messagePostRequest.channel());
        assertNotNull(messagePostRequest.threadTs());
        assertEquals(threadTs, messagePostRequest.threadTs().ts());
        assertEquals(new RbacRestrictionMessage(), messagePostRequest.message());

        verifyNoInteractions(summaryViewMapper, escalateViewMapper, ticketSummaryService);
    }

    @Test
    void whenUserIsSupport_processesRequest() {
        // given
        String userId = "U123456";

        ActionContext context = mock(ActionContext.class);
        BlockActionRequest request = mock(BlockActionRequest.class);
        BlockActionPayload payload =
                BlockActionPayload.builder().actions(List.of()).build();

        when(context.getRequestUserId()).thenReturn(userId);
        when(rbacService.isSupportBySlackId(SlackId.user(userId))).thenReturn(true);
        when(request.getPayload()).thenReturn(payload);

        // when
        handler.apply(request, context);

        // then
        verify(rbacService).isSupportBySlackId(SlackId.user(userId));
        verifyNoInteractions(summaryViewMapper, escalateViewMapper, ticketSummaryService, slackClient);
    }

    @Test
    void linkIssues_whenUserCanLink_opensModalWithoutTheSupportGate() {
        // given
        String userId = "U123456";
        TicketId ticketId = new TicketId(42);
        ActionContext context = mock(ActionContext.class);
        BlockActionRequest request = mock(BlockActionRequest.class);
        when(context.getRequestUserId()).thenReturn(userId);
        when(context.getTriggerId()).thenReturn("trigger");
        when(request.getPayload()).thenReturn(linkIssuesPayload(ticketId));
        when(issueLinkService.canLink(userId, ticketId)).thenReturn(true);
        when(issueLinkService.linksOf(ticketId)).thenReturn(ImmutableList.of("https://github.com/org/repo/issues/1"));

        // when
        handler.apply(request, context);

        // then
        ArgumentCaptor<ViewsOpenRequest> viewCaptor = ArgumentCaptor.captor();
        verify(slackClient).viewsOpen(viewCaptor.capture());
        assertEquals(
                TicketViewType.linkIssues.callbackId(),
                viewCaptor.getValue().getView().getCallbackId());
        assertEquals("42", viewCaptor.getValue().getView().getPrivateMetadata());
        verifyNoInteractions(rbacService);
        verify(slackClient, never()).postEphemeralMessage(any());
    }

    @Test
    void linkIssues_whenUserCannotLink_sendsRestrictionMessage() {
        // given
        String userId = "U123456";
        TicketId ticketId = new TicketId(42);
        ActionContext context = mock(ActionContext.class);
        BlockActionRequest request = mock(BlockActionRequest.class);
        when(context.getRequestUserId()).thenReturn(userId);
        when(request.getPayload()).thenReturn(linkIssuesPayload(ticketId));
        when(issueLinkService.canLink(userId, ticketId)).thenReturn(false);

        // when
        handler.apply(request, context);

        // then
        ArgumentCaptor<SlackPostEphemeralMessageRequest> messageCaptor = ArgumentCaptor.captor();
        verify(slackClient).postEphemeralMessage(messageCaptor.capture());
        assertEquals(userId, messageCaptor.getValue().userId());
        verify(slackClient, never()).viewsOpen(any());
    }

    @Test
    void summaryView_staysSupportOnly_evenForUsersWhoCanLinkIssues() {
        // given
        String userId = "U123456";
        ActionContext context = mock(ActionContext.class);
        BlockActionRequest request = mock(BlockActionRequest.class);
        BlockActionPayload.Action action = new BlockActionPayload.Action();
        action.setActionId(TicketOperation.summaryView.actionId());
        BlockActionPayload.Channel channel = new BlockActionPayload.Channel();
        channel.setId("C123456");
        BlockActionPayload payload = BlockActionPayload.builder()
                .actions(List.of(action))
                .channel(channel)
                .message(new Message())
                .build();
        when(context.getRequestUserId()).thenReturn(userId);
        when(request.getPayload()).thenReturn(payload);
        when(rbacService.isSupportBySlackId(SlackId.user(userId))).thenReturn(false);

        // when
        handler.apply(request, context);

        // then
        verify(slackClient).postEphemeralMessage(any());
        verify(slackClient, never()).viewsOpen(any());
        verifyNoInteractions(summaryViewMapper, ticketSummaryService, issueLinkService);
    }

    @Test
    void aPayloadMixingLinkIssuesWithAnotherAction_staysSupportOnly() {
        // given
        String userId = "U123456";
        ActionContext context = mock(ActionContext.class);
        BlockActionRequest request = mock(BlockActionRequest.class);
        BlockActionPayload.Action linkIssues = new BlockActionPayload.Action();
        linkIssues.setActionId(TicketOperation.linkIssues.actionId());
        linkIssues.setValue("42");
        BlockActionPayload.Action escalate = new BlockActionPayload.Action();
        escalate.setActionId(TicketOperation.escalate.actionId());
        BlockActionPayload.Channel channel = new BlockActionPayload.Channel();
        channel.setId("C123456");
        BlockActionPayload payload = BlockActionPayload.builder()
                .actions(List.of(linkIssues, escalate))
                .channel(channel)
                .message(new Message())
                .build();
        when(context.getRequestUserId()).thenReturn(userId);
        when(request.getPayload()).thenReturn(payload);
        when(rbacService.isSupportBySlackId(SlackId.user(userId))).thenReturn(false);

        // when
        handler.apply(request, context);

        // then
        ArgumentCaptor<SlackPostEphemeralMessageRequest> messageCaptor = ArgumentCaptor.captor();
        verify(slackClient).postEphemeralMessage(messageCaptor.capture());
        assertEquals(new RbacRestrictionMessage(), messageCaptor.getValue().message());
        verify(slackClient, never()).viewsOpen(any());
        verifyNoInteractions(escalateViewMapper, issueLinkService);
    }

    private static BlockActionPayload linkIssuesPayload(TicketId ticketId) {
        BlockActionPayload.Action action = new BlockActionPayload.Action();
        action.setActionId(TicketOperation.linkIssues.actionId());
        action.setValue(String.valueOf(ticketId.id()));
        BlockActionPayload.Channel channel = new BlockActionPayload.Channel();
        channel.setId("C123456");
        Message message = new Message();
        message.setThreadTs("1234567890.123456");
        return BlockActionPayload.builder()
                .actions(List.of(action))
                .channel(channel)
                .message(message)
                .build();
    }
}
