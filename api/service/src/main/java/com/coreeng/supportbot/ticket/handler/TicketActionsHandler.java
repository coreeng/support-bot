package com.coreeng.supportbot.ticket.handler;

import static com.slack.api.model.view.Views.view;

import com.coreeng.supportbot.issuelink.IssueLinkService;
import com.coreeng.supportbot.issuelink.IssueLinksViewMapper;
import com.coreeng.supportbot.rbac.RbacRestrictionMessage;
import com.coreeng.supportbot.rbac.RbacService;
import com.coreeng.supportbot.slack.MessageTs;
import com.coreeng.supportbot.slack.SlackBlockActionHandler;
import com.coreeng.supportbot.slack.SlackId;
import com.coreeng.supportbot.slack.client.SimpleSlackMessage;
import com.coreeng.supportbot.slack.client.SlackClient;
import com.coreeng.supportbot.slack.client.SlackPostEphemeralMessageRequest;
import com.coreeng.supportbot.ticket.EscalateViewMapper;
import com.coreeng.supportbot.ticket.TicketEscalateInput;
import com.coreeng.supportbot.ticket.TicketId;
import com.coreeng.supportbot.ticket.TicketOperation;
import com.coreeng.supportbot.ticket.TicketSummaryService;
import com.coreeng.supportbot.ticket.TicketSummaryView;
import com.coreeng.supportbot.ticket.TicketSummaryViewInput;
import com.coreeng.supportbot.ticket.TicketSummaryViewMapper;
import com.coreeng.supportbot.ticket.TicketViewType;
import com.slack.api.app_backend.interactive_components.payload.BlockActionPayload;
import com.slack.api.bolt.context.builtin.ActionContext;
import com.slack.api.bolt.request.builtin.BlockActionRequest;
import com.slack.api.methods.request.views.ViewsOpenRequest;
import java.util.List;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Component
@Slf4j
@RequiredArgsConstructor
public class TicketActionsHandler implements SlackBlockActionHandler {
    private final TicketSummaryViewMapper summaryViewMapper;
    private final EscalateViewMapper escalateViewMapper;
    private final SlackClient slackClient;
    private final TicketSummaryService ticketSummaryService;
    private final RbacService rbacService;
    private final IssueLinkService issueLinkService;
    private final IssueLinksViewMapper issueLinksViewMapper;

    @Override
    public Pattern getPattern() {
        return TicketOperation.NAME_PATTERN;
    }

    @Override
    public void apply(BlockActionRequest req, ActionContext context) {
        BlockActionPayload payload = req.getPayload();
        // Link Issues is also open to the escalated teams, so it checks its own permission.
        if (!isLinkIssues(payload) && !rbacService.isSupportBySlackId(SlackId.user(context.getRequestUserId()))) {
            log.atInfo()
                    .addArgument(context::getRequestUserId)
                    .log("Rejecting escalation request. User({}) is not a support team member");
            slackClient.postEphemeralMessage(SlackPostEphemeralMessageRequest.builder()
                    .message(new RbacRestrictionMessage())
                    .channel(payload.getChannel().getId())
                    .threadTs(MessageTs.ofOrNull(payload.getMessage().getThreadTs()))
                    .userId(context.getRequestUserId())
                    .build());
            return;
        }

        for (BlockActionPayload.Action action : payload.getActions()) {
            TicketOperation operation = TicketOperation.fromActionIdOrNull(action.getActionId());
            switch (operation) {
                case summaryView -> openSummaryView(context, action);
                case escalate -> escalateTicket(context, action);
                case linkIssues -> openLinkIssuesView(context, payload, action);
                case null -> log.warn("Unknown action: {}", action.getActionId());
            }
        }
    }

    private void openSummaryView(ActionContext context, BlockActionPayload.Action action) {
        TicketSummaryViewInput input = summaryViewMapper.parseTriggerInput(action.getValue());
        TicketSummaryView summary = ticketSummaryService.summaryView(input.ticketId());
        slackClient.viewsOpen(ViewsOpenRequest.builder()
                .triggerId(context.getTriggerId())
                .view(view(v -> summaryViewMapper
                        .render(summary, v)
                        .callbackId(TicketViewType.summary.callbackId())
                        .type("modal")
                        .clearOnClose(true)))
                .build());
    }

    private static boolean isLinkIssues(BlockActionPayload payload) {
        List<BlockActionPayload.Action> actions = payload.getActions();
        return actions != null
                && !actions.isEmpty()
                && actions.stream()
                        .allMatch(a -> TicketOperation.linkIssues.actionId().equals(a.getActionId()));
    }

    private void openLinkIssuesView(
            ActionContext context, BlockActionPayload payload, BlockActionPayload.Action action) {
        TicketId ticketId = new TicketId(Long.parseLong(action.getValue()));
        if (!issueLinkService.canLink(context.getRequestUserId(), ticketId)) {
            log.atInfo()
                    .addKeyValue("ticketId", ticketId.id())
                    .log("Rejecting Link Issues: user is neither in the support team nor in an escalated team");
            slackClient.postEphemeralMessage(SlackPostEphemeralMessageRequest.builder()
                    .message(SimpleSlackMessage.builder()
                            .text(":red_circle: Only support engineers and the teams this ticket is escalated to"
                                    + " can link issues.")
                            .build())
                    .channel(payload.getChannel().getId())
                    .threadTs(MessageTs.ofOrNull(payload.getMessage().getThreadTs()))
                    .userId(context.getRequestUserId())
                    .build());
            return;
        }
        slackClient.viewsOpen(ViewsOpenRequest.builder()
                .triggerId(context.getTriggerId())
                .view(view(v -> issueLinksViewMapper
                        .render(ticketId, issueLinkService.linksOf(ticketId), v)
                        .callbackId(TicketViewType.linkIssues.callbackId())
                        .type("modal")
                        .clearOnClose(true)))
                .build());
    }

    private void escalateTicket(ActionContext context, BlockActionPayload.Action action) {
        TicketEscalateInput input = escalateViewMapper.parseTriggerInput(action.getValue());
        slackClient.viewsOpen(ViewsOpenRequest.builder()
                .triggerId(context.getTriggerId())
                .view(view(v -> escalateViewMapper
                        .render(input, v)
                        .callbackId(TicketViewType.escalate.callbackId())
                        .type("modal")
                        .clearOnClose(true)))
                .build());
    }
}
