package com.coreeng.supportbot.ticket.handler;

import static com.slack.api.model.view.Views.view;
import static java.util.Objects.requireNonNull;

import com.coreeng.supportbot.issuelink.IssueLinkService;
import com.coreeng.supportbot.issuelink.IssueLinksViewMapper;
import com.coreeng.supportbot.rbac.RbacService;
import com.coreeng.supportbot.slack.SlackId;
import com.coreeng.supportbot.slack.SlackViewSubmitHandler;
import com.coreeng.supportbot.ticket.EscalateViewMapper;
import com.coreeng.supportbot.ticket.TicketConfirmSubmissionMapper;
import com.coreeng.supportbot.ticket.TicketEscalationValidator;
import com.coreeng.supportbot.ticket.TicketProcessingService;
import com.coreeng.supportbot.ticket.TicketSubmission;
import com.coreeng.supportbot.ticket.TicketSubmitResult;
import com.coreeng.supportbot.ticket.TicketSummaryViewMapper;
import com.coreeng.supportbot.ticket.TicketViewType;
import com.slack.api.app_backend.views.response.ViewSubmissionResponse;
import com.slack.api.bolt.context.builtin.ViewSubmissionContext;
import com.slack.api.bolt.request.builtin.ViewSubmissionRequest;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Component
@Slf4j
@RequiredArgsConstructor
public class TicketViewsSubmissionHandler implements SlackViewSubmitHandler {
    private final TicketProcessingService ticketProcessingService;
    private final TicketSummaryViewMapper ticketSummaryViewMapper;
    private final EscalateViewMapper escalateViewMapper;
    private final TicketEscalationValidator ticketEscalationValidator;
    private final TicketConfirmSubmissionMapper confirmSubmissionMapper;
    private final ExecutorService executor;
    private final RbacService rbacService;
    private final IssueLinkService issueLinkService;
    private final IssueLinksViewMapper issueLinksViewMapper;

    @Override
    public Pattern getPattern() {
        return TicketViewType.NAME_PATTERN;
    }

    @Override
    @SuppressWarnings("FutureReturnValueIgnored")
    public ViewSubmissionResponse apply(ViewSubmissionRequest request, ViewSubmissionContext context) {
        String callbackId = request.getPayload().getView().getCallbackId();
        TicketViewType viewType = TicketViewType.fromCallbackIdOrNull(callbackId);
        // Link Issues is also open to the escalated teams, so it checks its own permission.
        if (viewType != TicketViewType.linkIssues
                && !rbacService.isSupportBySlackId(SlackId.user(context.getRequestUserId()))) {
            log.atInfo()
                    .addArgument(context.getRequestUserId())
                    .log("Edit operation is not permitted for user({}), since it's not part of the support team");
            // Shouldn't happen, because we don't allow not-support users to open ticket forms,
            // So there is no actual need to display a proper message to user.
            // But it makes sense to leave this check for the safeguard.
            return new ViewSubmissionResponse();
        }

        switch (viewType) {
            case summary -> {
                TicketSubmission ticketSubmission = ticketSummaryViewMapper.extractSubmittedValues(
                        request.getPayload().getView());
                TicketSubmitResult result = ticketProcessingService.submit(ticketSubmission);
                switch (result) {
                    case TicketSubmitResult.Success() -> {
                        return new ViewSubmissionResponse();
                    }
                    case TicketSubmitResult.RequiresConfirmation c -> {
                        return ViewSubmissionResponse.builder()
                                .view(view(v -> confirmSubmissionMapper
                                        .render(c, v)
                                        .callbackId(TicketViewType.summaryConfirm.callbackId())
                                        .type("modal")))
                                .responseAction("update")
                                .build();
                    }
                }
            }
            case summaryConfirm -> {
                var submission = confirmSubmissionMapper.parseTriggerInput(
                        request.getPayload().getView().getPrivateMetadata());
                ticketProcessingService.submit(
                        submission.toBuilder().confirmed(true).build());
                return new ViewSubmissionResponse();
            }
            case escalate -> {
                var escalateRequest = escalateViewMapper.extractSubmittedValues(
                        request.getPayload().getView());
                TicketEscalationValidator.ValidationResult validationResult =
                        ticketEscalationValidator.validate(escalateRequest);
                if (!validationResult.isValid()) {
                    TicketEscalationValidator.Field field = requireNonNull(validationResult.field());
                    return ViewSubmissionResponse.builder()
                            .responseAction("errors")
                            .errors(Map.of(
                                    escalateViewMapper.toActionId(field),
                                    requireNonNull(validationResult.errorMessage())))
                            .build();
                }
                executor.submit(() -> ticketProcessingService.escalate(escalateRequest));
                return new ViewSubmissionResponse();
            }
            case linkIssues -> {
                var submission = issueLinksViewMapper.extractSubmittedValues(
                        request.getPayload().getView());
                String userId = context.getRequestUserId();
                // Close the modal at once and do the work after, as Slack expects an answer within 3 seconds.
                executor.submit(() -> linkIssues(submission, userId));
                return new ViewSubmissionResponse();
            }
            case null -> {
                log.warn("Unexpected callbackId({})", callbackId);
                return ViewSubmissionResponse.builder()
                        .errors(Map.of("Unexpected error occurred", ""))
                        .build();
            }
        }
    }

    private void linkIssues(IssueLinksViewMapper.Submission submission, String userId) {
        try {
            if (!issueLinkService.canLink(userId, submission.ticketId())) {
                // Rare: the modal only opens for users who can link, but membership can change while it's open.
                log.atInfo()
                        .addKeyValue("ticketId", submission.ticketId().id())
                        .log("Link Issues submission is not permitted for this user");
                issueLinkService.reportNotPermitted(submission.ticketId(), userId);
                return;
            }
            // Lines that aren't links are skipped and reported to the user, not rejected in the modal.
            issueLinkService.replace(submission.ticketId(), submission.urls(), submission.notifyThread(), userId);
        } catch (RuntimeException e) {
            log.atError()
                    .setCause(e)
                    .addKeyValue("ticketId", submission.ticketId().id())
                    .log("Could not save the ticket's issue links");
            // The modal has already closed, so tell the user here rather than leave them thinking it worked.
            issueLinkService.reportNotSaved(submission.ticketId(), userId);
        }
    }
}
