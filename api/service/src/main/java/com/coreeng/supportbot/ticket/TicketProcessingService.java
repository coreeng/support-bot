package com.coreeng.supportbot.ticket;

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.collect.ImmutableList.toImmutableList;

import com.coreeng.supportbot.config.SlackChannelRegistry;
import com.coreeng.supportbot.config.SlackTicketsProps;
import com.coreeng.supportbot.config.SupportTeamProps;
import com.coreeng.supportbot.config.TicketAssignmentProps;
import com.coreeng.supportbot.escalation.EscalationQueryService;
import com.coreeng.supportbot.issuelink.IssueLink;
import com.coreeng.supportbot.issuelink.IssueLinkRepository;
import com.coreeng.supportbot.prtracking.PrDetectionOutcome;
import com.coreeng.supportbot.prtracking.PrDetectionService;
import com.coreeng.supportbot.rbac.RbacService;
import com.coreeng.supportbot.slack.MessageRef;
import com.coreeng.supportbot.slack.SlackException;
import com.coreeng.supportbot.slack.SlackId;
import com.coreeng.supportbot.slack.events.MessageDeleted;
import com.coreeng.supportbot.slack.events.MessagePosted;
import com.coreeng.supportbot.slack.events.ReactionAdded;
import com.coreeng.supportbot.slack.events.SlackEvent;
import com.coreeng.supportbot.ticket.slack.TicketSlackService;
import com.google.common.collect.ImmutableList;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class TicketProcessingService {
    private final TicketRepository repository;
    private final TicketSlackService slackService;
    private final EscalationQueryService escalationQueryService;
    private final SlackTicketsProps slackTicketsProps;
    private final SlackChannelRegistry channelRegistry;
    private final TicketAssignmentProps assignmentProps;
    private final ApplicationEventPublisher publisher;
    private final Optional<PrDetectionService> prDetectionService;
    private final RbacService rbacService;
    private final SupportTeamProps supportTeamProps;
    private final IssueLinkRepository issueLinkRepository;

    @Autowired
    public TicketProcessingService(
            TicketRepository repository,
            TicketSlackService slackService,
            EscalationQueryService escalationQueryService,
            SlackTicketsProps slackTicketsProps,
            SlackChannelRegistry channelRegistry,
            TicketAssignmentProps assignmentProps,
            ApplicationEventPublisher publisher,
            Optional<PrDetectionService> prDetectionService,
            RbacService rbacService,
            SupportTeamProps supportTeamProps,
            IssueLinkRepository issueLinkRepository) {
        this.repository = repository;
        this.slackService = slackService;
        this.escalationQueryService = escalationQueryService;
        this.slackTicketsProps = slackTicketsProps;
        this.channelRegistry = channelRegistry;
        this.assignmentProps = assignmentProps;
        this.publisher = publisher;
        this.prDetectionService = prDetectionService;
        this.rbacService = rbacService;
        this.supportTeamProps = supportTeamProps;
        this.issueLinkRepository = issueLinkRepository;
    }

    public void handleMessagePosted(MessagePosted e) {
        if (isQueryEvent(e)) {
            String channelId = e.messageRef().channelId();
            boolean hasPrLink = channelRegistry.shouldTrackPrs(channelId)
                    && prDetectionService.isPresent()
                    && prDetectionService.get().containsPrLinks(e.message());

            // A message becomes a query/ticket when the channel tracks normal queries (QUERIES or
            // BOTH), or when it carries a PR link. In a PRS-only channel the normal query flow is
            // suppressed, so a plain message with no PR link is ignored.
            boolean shouldCreateQuery = channelRegistry.shouldTrackQueries(channelId) || hasPrLink;
            if (!shouldCreateQuery) {
                return;
            }

            repository.createQueryIfNotExists(e.messageRef());
            log.atInfo().addArgument(e::messageRef).log("Query is created on message({})");

            if (hasPrLink) {
                PrDetectionOutcome outcome = handlePrDetectionForQueryEvent(prDetectionService.get(), e);
                if (outcome.shouldCloseTicket()) {
                    Ticket ticket = repository.findTicketByQuery(e.messageRef());
                    if (ticket == null || ticket.id() == null) {
                        log.atWarn()
                                .addArgument(e::messageRef)
                                .log("PR detection requested ticket close but no ticket exists for query({})");
                        return;
                    }
                    closeForPrResolution(checkNotNull(ticket.id()), outcome.closingTags(), outcome.closingImpact());
                }
            }
            return;
        }

        MessageRef queryRef = e.messageRef().toThreadRef();
        Ticket ticket = repository.findTicketByQuery(queryRef);
        if (ticket == null) {
            log.atDebug().addArgument(queryRef::ts).log("No ticket for query({}). Ignoring posted message.");
            return;
        }

        if (ticket.status() == TicketStatus.stale) {
            Ticket updatedTicket = repository.updateTicket(ticket.toBuilder()
                    .status(TicketStatus.opened)
                    .lastInteractedAt(Instant.now())
                    .build());
            onStatusUpdate(updatedTicket);
        } else {
            TicketId ticketId = checkNotNull(ticket.id());
            repository.touchTicketById(ticketId, Instant.now());
        }

        if (channelRegistry.shouldTrackPrs(ticket.channelId())) {
            prDetectionService.ifPresent(svc -> {
                PrDetectionOutcome outcome = handlePrDetectionSafely(svc, e, ticket);
                if (outcome.shouldCloseTicket()) {
                    closeForPrResolution(checkNotNull(ticket.id()), outcome.closingTags(), outcome.closingImpact());
                }
            });
        }
    }

    private PrDetectionOutcome handlePrDetectionSafely(PrDetectionService svc, MessagePosted event, Ticket ticket) {
        try {
            return svc.handleMessagePosted(event, ticket);
        } catch (Exception ex) {
            log.atError()
                    .setCause(ex)
                    .addKeyValue("ticketId", ticket.id() != null ? ticket.id().id() : null)
                    .addKeyValue("channelId", ticket.channelId())
                    .addKeyValue("queryTs", ticket.queryTs().ts())
                    .addArgument(event::messageRef)
                    .log("PR detection failed for message({}); continuing ticket processing");
            return PrDetectionOutcome.skipped();
        }
    }

    private PrDetectionOutcome handlePrDetectionForQueryEvent(PrDetectionService svc, MessagePosted event) {
        Ticket existingTicket = repository.findTicketByQuery(event.messageRef());
        if (existingTicket != null) {
            return handlePrDetectionSafely(svc, event, existingTicket);
        }
        Supplier<Ticket> ticketCreator = () -> createTicket(event.messageRef());
        try {
            return svc.handleQueryMessagePosted(event, ticketCreator);
        } catch (Exception ex) {
            log.atError()
                    .setCause(ex)
                    .addKeyValue("channelId", event.messageRef().channelId())
                    .addKeyValue("queryTs", event.messageRef().actualThreadTs().ts())
                    .addArgument(event::messageRef)
                    .log("PR detection failed for query message({}); continuing ticket processing");
            return PrDetectionOutcome.skipped();
        }
    }

    private Ticket createTicket(MessageRef queryRef) {
        Ticket newTicket = Ticket.createNew(queryRef.actualThreadTs(), queryRef.channelId());
        newTicket = repository.createTicketIfNotExists(newTicket);
        TicketId newTicketId = checkNotNull(newTicket.id());
        log.atInfo()
                .addKeyValue("ticketId", newTicketId.id())
                .log("Ticket auto-created for PR-link message({})", queryRef.actualThreadTs());

        if (newTicket.createdMessageTs() == null) {
            MessageRef postedMessageRef = slackService.postTicketForm(
                    new MessageRef(queryRef.actualThreadTs(), queryRef.channelId()),
                    new TicketCreatedMessage(
                            newTicketId,
                            newTicket.status(),
                            newTicket.statusLog().getLast().date()));
            newTicket = repository.updateTicket(newTicket.toBuilder()
                    .createdMessageTs(postedMessageRef.ts())
                    .lastInteractedAt(Instant.now())
                    .build());
        } else {
            log.atInfo().addArgument(queryRef::actualThreadTs).log("Ticket form already posted to message({})");
        }
        return newTicket;
    }

    public void handleMessageDeleted(MessageDeleted e) {
        if (!isQueryMessageRef(e.messageRef())) {
            log.atDebug().addArgument(e::messageRef).log("Ignoring message deletion for non-query message({})");
            return;
        }

        boolean deleted = repository.deleteQueryIfNoTicket(e.messageRef());
        if (deleted) {
            log.atInfo()
                    .addKeyValue("action", "query_deleted")
                    .addArgument(e::messageRef)
                    .log("Query deleted because message was deleted and no ticket exists({})");
        } else {
            log.atInfo().addArgument(e::messageRef).log("Message deleted but query kept because ticket exists({})");
        }
    }

    /**
     * This method should be idempotent, so users can re-add reaction without any visible problem.
     * It can also be used as a way to try to fix any transient problem
     */
    public void handleReactionAdded(ReactionAdded e) {
        if (!isQueryEvent(e)) {
            return;
        }

        // Reaction-driven ticket creation is part of the normal query flow, so it is suppressed in
        // PRS-only channels (where tickets are created solely from PR links).
        if (!channelRegistry.shouldTrackQueries(e.messageRef().channelId())) {
            return;
        }

        if (!Objects.equals(e.reaction(), slackTicketsProps.expectedInitialReaction())) {
            log.atDebug().addArgument(e::reaction).log("Skipping event. Unexpected reaction({})");
            return;
        }

        // For reaction events, the Slack doesn't provide thread context.
        // We need to fetch the message to check if it's a thread reply.
        if (slackService.isThreadReply(e.messageRef())) {
            log.atDebug().addArgument(e.messageRef()::ts).log("Skipping reaction on thread reply message({})");
            return;
        }

        Ticket newTicket =
                Ticket.createNew(e.messageRef().actualThreadTs(), e.messageRef().channelId());
        if (assignmentProps.enabled()) {
            newTicket =
                    newTicket.toBuilder().assignedTo(SlackId.user(e.userId())).build();
        } else {
            log.atDebug().log("Assignment disabled by config; skipping assignment");
        }
        newTicket = repository.createTicketIfNotExists(newTicket);
        TicketId newTicketId = checkNotNull(newTicket.id());
        log.atInfo()
                .addKeyValue("ticketId", newTicketId.id())
                .log("Ticket created on reaction to message({})", e.messageRef().actualThreadTs());

        slackService.markPostTracked(
                new MessageRef(e.messageRef().actualThreadTs(), e.messageRef().channelId()));

        if (newTicket.createdMessageTs() == null) {
            // It's not really idempotent, since it's not atomic (one thing can succeed while the other one fail)
            // In the worst case, multiple forms will be posted, which is not a big issue
            MessageRef postedMessageRef = slackService.postTicketForm(
                    new MessageRef(
                            e.messageRef().actualThreadTs(), e.messageRef().channelId()),
                    new TicketCreatedMessage(
                            newTicketId,
                            newTicket.status(),
                            newTicket.statusLog().getLast().date()));
            repository.updateTicket(newTicket.toBuilder()
                    .createdMessageTs(postedMessageRef.ts())
                    .lastInteractedAt(Instant.now())
                    .build());
        } else {
            log.atInfo()
                    .addArgument(() -> e.messageRef().actualThreadTs())
                    .log("Ticket form is already posted to message({})");
        }
    }

    public TicketSubmitResult submit(TicketSubmission submission) {
        Ticket ticket = repository.findTicketById(submission.ticketId());
        if (ticket == null) {
            throw new IllegalStateException("Ticket not found: " + submission.ticketId());
        }

        if (!submission.confirmed()
                && ticket.status() != TicketStatus.closed
                && submission.status() == TicketStatus.closed) {
            TicketId ticketId = checkNotNull(ticket.id());
            long unresolvedEscalations = escalationQueryService.countNotResolvedByTicketId(ticketId);
            if (unresolvedEscalations > 0) {
                return new TicketSubmitResult.RequiresConfirmation(
                        submission, new TicketSubmitResult.ConfirmationCause(unresolvedEscalations));
            }
        }

        boolean isClosing = submission.status() == TicketStatus.closed;
        Ticket updatedTicket = repository.updateTicket(ticket.toBuilder()
                .status(submission.status())
                .team(submission.authorsTeam())
                .tags(submission.tags())
                .impact(submission.impact())
                .assignedTo(submission.assignedTo() != null ? SlackId.user(submission.assignedTo()) : null)
                .lastInteractedAt(isClosing ? ticket.lastInteractedAt() : Instant.now())
                .build());

        log.atInfo()
                .addKeyValue("ticketId", checkNotNull(updatedTicket.id()).id())
                .log("Ticket submitted");

        if (ticket.status() != updatedTicket.status()) {
            onStatusUpdate(updatedTicket);
        }
        return new TicketSubmitResult.Success();
    }

    public void escalate(EscalateRequest request) {
        Ticket ticket = repository.findTicketById(request.ticketId());
        if (ticket == null) {
            log.atWarn().addArgument(request::ticketId).log("Trying to escalate non-existing ticket: {}");
            throw new IllegalArgumentException("Ticket doesn't exist");
        }
        if (ticket.status() == TicketStatus.closed) {
            log.atWarn().addArgument(request::ticketId).log("Trying to escalate closed ticket: {}");
            throw new IllegalArgumentException("Ticket is closed");
        }

        publisher.publishEvent(new TicketEscalated(ticket, request.team(), request.threadPermalink(), request.tags()));
        log.atInfo().addKeyValue("ticketId", checkNotNull(ticket.id()).id()).log("Ticket escalated");
        slackService.markTicketEscalated(ticket.queryRef());
    }

    public void closeForPrResolution(TicketId ticketId, ImmutableList<String> tags, String impact) {
        Ticket ticket = repository.findTicketById(ticketId);
        if (ticket == null) {
            log.atWarn().addArgument(ticketId).log("Ticket {} not found for bot close, skipping");
            return;
        }
        if (ticket.status() == TicketStatus.closed) {
            log.atDebug().addArgument(ticketId).log("Ticket {} already closed, skipping");
            return;
        }
        Ticket updated = repository.updateTicket(ticket.toBuilder()
                .status(TicketStatus.closed)
                .tags(tags)
                .impact(impact)
                .build());
        onStatusUpdate(updated);
        log.atInfo()
                .addKeyValue("ticketId", ticketId.id())
                .log("Ticket closed automatically — all tracked PRs resolved");
    }

    public void markAsStale(TicketId ticketId) {
        Ticket ticket = repository.findTicketById(ticketId);
        if (ticket == null) {
            log.warn("Ticket with id {} not found", ticketId);
            return;
        }
        if (ticket.status() != TicketStatus.opened) {
            log.atWarn()
                    .addArgument(ticket::id)
                    .log("Ticket({}) can't be marked stale, because it's not open anymore.");
            return;
        }

        log.atInfo().addKeyValue("ticketId", checkNotNull(ticket.id()).id()).log("Marking ticket as stale");
        StalenessTagTarget target = resolveStalenessTarget(ticket);
        slackService.warnStaleness(ticket.queryRef(), target);
        Ticket updatedTicket = repository.updateTicket(ticket.toBuilder()
                .status(TicketStatus.stale)
                .lastInteractedAt(Instant.now())
                .build());
        onStatusUpdate(updatedTicket);
    }

    public void remindOfStaleTicket(TicketId ticketId) {
        Ticket ticket = repository.findTicketById(ticketId);
        if (ticket == null) {
            log.warn("Ticket with id {} not found", ticketId);
            return;
        }
        if (ticket.status() != TicketStatus.stale) {
            log.atWarn().addArgument(ticket::id).log("Ticket({}) is not stale, skipping remind");
            return;
        }

        log.info("Reminding of stale ticket {}", ticketId);
        StalenessTagTarget target = resolveStalenessTarget(ticket);
        slackService.warnStaleness(ticket.queryRef(), target);
        repository.touchTicketById(ticketId, Instant.now());
    }

    StalenessTagTarget resolveStalenessTarget(Ticket ticket) {
        if (ticket.queryRef().ts().mocked()) {
            return new StalenessTagTarget.Squad(supportTeamProps.slackId());
        }

        if (assignmentProps.enabled() && ticket.assignedTo() != null) {
            return new StalenessTagTarget.User(ticket.assignedTo().id());
        }

        try {
            List<String> eyesReactorIds =
                    slackService.getReactionUserIds(ticket.queryRef(), slackTicketsProps.expectedInitialReaction());
            if (eyesReactorIds != null) {
                for (String userId : eyesReactorIds) {
                    if (rbacService.isSupportBySlackId(SlackId.user(userId))) {
                        return new StalenessTagTarget.User(userId);
                    }
                }
            }
        } catch (SlackException e) {
            log.atError()
                    .setCause(e)
                    .addKeyValue("ticketId", ticket.id() != null ? ticket.id().id() : null)
                    .addKeyValue("channelId", ticket.channelId())
                    .log("Slack API error resolving staleness tag target, falling back to squad");
        }

        return new StalenessTagTarget.Squad(supportTeamProps.slackId());
    }

    @NonNull private Ticket onStatusUpdate(Ticket ticket) {
        Instant statusLogTime = ticket.status() == TicketStatus.closed ? ticket.lastInteractedAt() : Instant.now();
        Ticket updatedTicket = repository.insertStatusLog(ticket, statusLogTime);
        log.atInfo()
                .addKeyValue("ticketId", checkNotNull(updatedTicket.id()).id())
                .log("Ticket status changed");
        slackService.editTicketForm(
                new MessageRef(Objects.requireNonNull(updatedTicket.createdMessageTs()), updatedTicket.channelId()),
                new TicketCreatedMessage(
                        checkNotNull(updatedTicket.id()),
                        updatedTicket.status(),
                        updatedTicket.statusLog().getLast().date(),
                        issueLinkRepository.findByTicketId(checkNotNull(updatedTicket.id())).stream()
                                .map(IssueLink::of)
                                .collect(toImmutableList())));
        if (updatedTicket.status() == TicketStatus.closed) {
            slackService.markTicketClosed(new MessageRef(updatedTicket.queryTs(), updatedTicket.channelId()));
        } else {
            slackService.unmarkTicketClosed(new MessageRef(updatedTicket.queryTs(), updatedTicket.channelId()));
        }

        publisher.publishEvent(new TicketStatusChanged(checkNotNull(ticket.id()), ticket.status()));
        return updatedTicket;
    }

    private boolean isQueryEvent(SlackEvent event) {
        return isQueryMessageRef(event.messageRef());
    }

    private boolean isQueryMessageRef(MessageRef messageRef) {
        return channelRegistry.isMonitored(messageRef.channelId()) && !messageRef.isReply();
    }
}
