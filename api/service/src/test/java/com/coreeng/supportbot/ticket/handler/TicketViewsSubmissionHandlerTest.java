package com.coreeng.supportbot.ticket.handler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.coreeng.supportbot.issuelink.IssueLinkService;
import com.coreeng.supportbot.issuelink.IssueLinksViewMapper;
import com.coreeng.supportbot.rbac.RbacService;
import com.coreeng.supportbot.slack.SlackId;
import com.coreeng.supportbot.ticket.EscalateRequest;
import com.coreeng.supportbot.ticket.EscalateViewMapper;
import com.coreeng.supportbot.ticket.TicketConfirmSubmissionMapper;
import com.coreeng.supportbot.ticket.TicketEscalationValidator;
import com.coreeng.supportbot.ticket.TicketId;
import com.coreeng.supportbot.ticket.TicketProcessingService;
import com.coreeng.supportbot.ticket.TicketSummaryViewMapper;
import com.coreeng.supportbot.ticket.TicketViewType;
import com.google.common.collect.ImmutableList;
import com.slack.api.app_backend.views.payload.ViewSubmissionPayload;
import com.slack.api.app_backend.views.response.ViewSubmissionResponse;
import com.slack.api.bolt.context.builtin.ViewSubmissionContext;
import com.slack.api.bolt.request.builtin.ViewSubmissionRequest;
import com.slack.api.model.view.View;
import com.slack.api.model.view.ViewState;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TicketViewsSubmissionHandlerTest {
    @Mock
    private TicketProcessingService ticketProcessingService;

    @Mock
    private TicketSummaryViewMapper ticketSummaryViewMapper;

    @Mock
    private EscalateViewMapper escalateViewMapper;

    @Mock
    private TicketEscalationValidator ticketEscalationValidator;

    @Mock
    private TicketConfirmSubmissionMapper confirmSubmissionMapper;

    @Mock
    private ExecutorService executor;

    @Mock
    private RbacService rbacService;

    @Mock
    private IssueLinkService issueLinkService;

    private TicketViewsSubmissionHandler handler;

    @BeforeEach
    void setUp() {
        handler = new TicketViewsSubmissionHandler(
                ticketProcessingService,
                ticketSummaryViewMapper,
                escalateViewMapper,
                ticketEscalationValidator,
                confirmSubmissionMapper,
                executor,
                rbacService,
                issueLinkService,
                new IssueLinksViewMapper());
    }

    @Test
    void whenUserIsNotSupport_returnsEmptyResponse() {
        // given
        String userId = "U123456";
        ViewSubmissionContext context = mock(ViewSubmissionContext.class);
        ViewSubmissionRequest request = mock(ViewSubmissionRequest.class);
        ViewSubmissionPayload payload = ViewSubmissionPayload.builder()
                .view(View.builder()
                        .callbackId(TicketViewType.summary.callbackId())
                        .build())
                .build();

        when(context.getRequestUserId()).thenReturn(userId);
        when(rbacService.isSupportBySlackId(SlackId.user(userId))).thenReturn(false);
        when(request.getPayload()).thenReturn(payload);

        // when
        ViewSubmissionResponse response = handler.apply(request, context);

        // then
        assertEquals(new ViewSubmissionResponse(), response);
        verify(rbacService).isSupportBySlackId(SlackId.user(userId));
        verifyNoInteractions(
                ticketProcessingService, ticketSummaryViewMapper, escalateViewMapper, confirmSubmissionMapper);
    }

    @Test
    void escalate_whenUserIsNotSupport_isRefused() {
        // given: Escalate stays support-only, though an escalated team's members may link issues
        String userId = "U123456";
        ViewSubmissionContext context = mock(ViewSubmissionContext.class);
        ViewSubmissionRequest request = mock(ViewSubmissionRequest.class);
        ViewSubmissionPayload payload = ViewSubmissionPayload.builder()
                .view(View.builder()
                        .callbackId(TicketViewType.escalate.callbackId())
                        .build())
                .build();
        when(context.getRequestUserId()).thenReturn(userId);
        when(rbacService.isSupportBySlackId(SlackId.user(userId))).thenReturn(false);
        when(request.getPayload()).thenReturn(payload);

        // when
        ViewSubmissionResponse response = handler.apply(request, context);

        // then
        assertEquals(new ViewSubmissionResponse(), response);
        verifyNoInteractions(
                ticketProcessingService, escalateViewMapper, ticketEscalationValidator, executor, issueLinkService);
    }

    @Test
    void whenUserIsSupport_processesRequest() {
        // given
        String userId = "U123456";

        ViewSubmissionContext context = mock(ViewSubmissionContext.class);
        ViewSubmissionRequest request = mock(ViewSubmissionRequest.class);
        ViewSubmissionPayload payload = ViewSubmissionPayload.builder()
                .view(View.builder().callbackId("something-random").build())
                .build();

        when(context.getRequestUserId()).thenReturn(userId);
        when(rbacService.isSupportBySlackId(SlackId.user(userId))).thenReturn(true);
        when(request.getPayload()).thenReturn(payload);

        // when
        ViewSubmissionResponse response = handler.apply(request, context);

        // then
        verify(rbacService).isSupportBySlackId(SlackId.user(userId));
        assertFalse(response.getErrors().isEmpty());
        assertNull(response.getView());
    }

    @Test
    void whenEscalationValidationFails_returnsSlackFieldErrors() {
        String userId = "U123456";
        ViewSubmissionContext context = mock(ViewSubmissionContext.class);
        ViewSubmissionRequest request = mock(ViewSubmissionRequest.class);
        View view =
                View.builder().callbackId(TicketViewType.escalate.callbackId()).build();
        ViewSubmissionPayload payload =
                ViewSubmissionPayload.builder().view(view).build();
        EscalateRequest escalateRequest = EscalateRequest.builder()
                .ticketId(new com.coreeng.supportbot.ticket.TicketId(42))
                .team("unknown")
                .tags(ImmutableList.of())
                .build();

        when(context.getRequestUserId()).thenReturn(userId);
        when(rbacService.isSupportBySlackId(SlackId.user(userId))).thenReturn(true);
        when(request.getPayload()).thenReturn(payload);
        when(escalateViewMapper.extractSubmittedValues(view)).thenReturn(escalateRequest);
        when(ticketEscalationValidator.validate(escalateRequest))
                .thenReturn(TicketEscalationValidator.ValidationResult.invalid(
                        TicketEscalationValidator.Field.team, "team must be a valid escalation team"));
        when(escalateViewMapper.toActionId(TicketEscalationValidator.Field.team))
                .thenReturn("escalation-team");

        ViewSubmissionResponse response = handler.apply(request, context);

        assertEquals("errors", response.getResponseAction());
        assertEquals(
                "team must be a valid escalation team", response.getErrors().get("escalation-team"));
        verify(ticketProcessingService, org.mockito.Mockito.never()).escalate(any());
    }

    @Test
    void linkIssues_whenUserCanLink_replacesLinksWithoutTheSupportGate() {
        String userId = "U123456";
        ViewSubmissionContext context = mock(ViewSubmissionContext.class);
        ViewSubmissionRequest request = mock(ViewSubmissionRequest.class);
        when(context.getRequestUserId()).thenReturn(userId);
        when(request.getPayload())
                .thenReturn(linkIssuesPayload(
                        " https://github.com/org/repo/issues/1 \n\nhttps://example.com/browse/KEY-2", true));
        when(issueLinkService.canLink(userId, new TicketId(42))).thenReturn(true);
        runSubmittedWorkNow();

        ViewSubmissionResponse response = handler.apply(request, context);

        assertEquals(new ViewSubmissionResponse(), response);
        verify(issueLinkService)
                .replace(
                        new TicketId(42),
                        ImmutableList.of("https://github.com/org/repo/issues/1", "https://example.com/browse/KEY-2"),
                        true,
                        userId);
        verifyNoInteractions(rbacService, ticketProcessingService);
    }

    @Test
    void linkIssues_closesTheModalAndHandsEveryLineToTheService() {
        String userId = "U123456";
        ViewSubmissionContext context = mock(ViewSubmissionContext.class);
        ViewSubmissionRequest request = mock(ViewSubmissionRequest.class);
        when(context.getRequestUserId()).thenReturn(userId);
        when(request.getPayload()).thenReturn(linkIssuesPayload("example.org\norg/repo#12", false));
        when(issueLinkService.canLink(userId, new TicketId(42))).thenReturn(true);
        runSubmittedWorkNow();

        ViewSubmissionResponse response = handler.apply(request, context);

        assertEquals(new ViewSubmissionResponse(), response);
        verify(issueLinkService)
                .replace(new TicketId(42), ImmutableList.of("https://example.org", "org/repo#12"), false, userId);
    }

    @Test
    void linkIssues_whenUserCannotLink_changesNothing() {
        String userId = "U123456";
        ViewSubmissionContext context = mock(ViewSubmissionContext.class);
        ViewSubmissionRequest request = mock(ViewSubmissionRequest.class);
        when(context.getRequestUserId()).thenReturn(userId);
        when(request.getPayload()).thenReturn(linkIssuesPayload("https://github.com/org/repo/issues/1", false));
        when(issueLinkService.canLink(userId, new TicketId(42))).thenReturn(false);
        runSubmittedWorkNow();

        ViewSubmissionResponse response = handler.apply(request, context);

        assertEquals(new ViewSubmissionResponse(), response);
        verify(issueLinkService, never()).replace(any(), any(), anyBoolean(), any());
        verify(issueLinkService).reportNotPermitted(new TicketId(42), userId);
    }

    @Test
    void linkIssues_closesTheModalBeforeTheLinksAreSaved() {
        String userId = "U123456";
        ViewSubmissionContext context = mock(ViewSubmissionContext.class);
        ViewSubmissionRequest request = mock(ViewSubmissionRequest.class);
        when(context.getRequestUserId()).thenReturn(userId);
        when(request.getPayload()).thenReturn(linkIssuesPayload("https://github.com/org/repo/issues/1", false));

        ViewSubmissionResponse response = handler.apply(request, context);

        assertEquals(new ViewSubmissionResponse(), response);
        verify(executor).submit(any(Runnable.class));
        verifyNoInteractions(issueLinkService);
    }

    @Test
    void linkIssues_whenSavingFails_theUserIsToldInsteadOfAnErrorBeingThrown() {
        String userId = "U123456";
        ViewSubmissionContext context = mock(ViewSubmissionContext.class);
        ViewSubmissionRequest request = mock(ViewSubmissionRequest.class);
        when(context.getRequestUserId()).thenReturn(userId);
        when(request.getPayload()).thenReturn(linkIssuesPayload("https://github.com/org/repo/issues/1", false));
        when(issueLinkService.canLink(userId, new TicketId(42))).thenThrow(new IllegalStateException("boom"));
        runSubmittedWorkNow();

        ViewSubmissionResponse response = handler.apply(request, context);

        assertEquals(new ViewSubmissionResponse(), response);
        verify(issueLinkService, never()).replace(any(), any(), anyBoolean(), any());
        verify(issueLinkService).reportNotSaved(new TicketId(42), userId);
    }

    /** Runs work handed to the executor straight away, so its effects can be checked after {@code apply}. */
    private void runSubmittedWorkNow() {
        when(executor.submit(any(Runnable.class))).thenAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        });
    }

    private static ViewSubmissionPayload linkIssuesPayload(String urls, boolean notifyThread) {
        ViewState.Value urlsValue = new ViewState.Value();
        urlsValue.setValue(urls);
        ViewState.Value notifyValue = new ViewState.Value();
        if (notifyThread) {
            ViewState.SelectedOption option = new ViewState.SelectedOption();
            option.setValue("notify");
            notifyValue.setSelectedOptions(List.of(option));
        }
        ViewState state = new ViewState();
        state.setValues(Map.of(
                IssueLinksViewMapper.URLS_BLOCK_ID,
                Map.of(IssueLinksViewMapper.URLS_BLOCK_ID, urlsValue),
                IssueLinksViewMapper.NOTIFY_BLOCK_ID,
                Map.of(IssueLinksViewMapper.NOTIFY_BLOCK_ID, notifyValue)));
        View view = View.builder()
                .callbackId(TicketViewType.linkIssues.callbackId())
                .privateMetadata("42")
                .state(state)
                .build();
        return ViewSubmissionPayload.builder().view(view).build();
    }
}
