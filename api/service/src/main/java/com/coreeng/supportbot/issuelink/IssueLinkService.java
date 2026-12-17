package com.coreeng.supportbot.issuelink;

import static com.google.common.collect.ImmutableList.toImmutableList;

import com.coreeng.supportbot.escalation.Escalation;
import com.coreeng.supportbot.escalation.EscalationAckService;
import com.coreeng.supportbot.escalation.EscalationQueryService;
import com.coreeng.supportbot.rbac.RbacService;
import com.coreeng.supportbot.slack.MessageRef;
import com.coreeng.supportbot.slack.SlackId;
import com.coreeng.supportbot.slack.client.SimpleSlackMessage;
import com.coreeng.supportbot.slack.client.SlackClient;
import com.coreeng.supportbot.slack.client.SlackPostEphemeralMessageRequest;
import com.coreeng.supportbot.slack.client.SlackPostMessageRequest;
import com.coreeng.supportbot.ticket.Ticket;
import com.coreeng.supportbot.ticket.TicketCreatedMessage;
import com.coreeng.supportbot.ticket.TicketId;
import com.coreeng.supportbot.ticket.TicketRepository;
import com.coreeng.supportbot.ticket.slack.TicketSlackService;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * Links tickets to the issues tracking their work. Links are only ever set explicitly, through the Link Issues
 * modal; the ticket card in the thread always shows the current links.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class IssueLinkService {
    private final IssueLinkRepository repository;
    private final TicketRepository ticketRepository;
    private final EscalationQueryService escalationQueryService;
    private final EscalationAckService escalationAckService;
    private final RbacService rbacService;
    private final TicketSlackService ticketSlackService;
    private final SlackClient slackClient;

    /** Support engineers, and members of any team the ticket has been escalated to, can link issues. */
    public boolean canLink(String userId, TicketId ticketId) {
        if (rbacService.isSupportBySlackId(SlackId.user(userId))) {
            return true;
        }
        return escalationQueryService.listByTicketId(ticketId).stream()
                .map(Escalation::team)
                .filter(Objects::nonNull)
                .distinct()
                .anyMatch(team -> escalationAckService.isEscalatedTeamMember(team, userId));
    }

    public ImmutableList<String> linksOf(TicketId ticketId) {
        return repository.findByTicketId(ticketId);
    }

    public ImmutableList<LinkedIssue> listIssues(@Nullable LocalDate dateFrom, @Nullable LocalDate dateTo) {
        return repository.listIssues(dateFrom, dateTo);
    }

    /**
     * Makes the ticket's links exactly the valid URLs among {@code urls}, then refreshes the ticket card. With {@code
     * notifyThread}, also posts one thread reply listing the links that were added. Lines that aren't URLs, links too
     * long to store or carrying a credential, and links past what the Link Issues box can show again, are skipped and
     * reported to {@code userId} only; credentials and over-long links are never repeated back. The links are saved
     * even if Slack can't be updated.
     */
    public void replace(TicketId ticketId, List<String> urls, boolean notifyThread, String userId) {
        Ticket ticket = ticketRepository.findTicketById(ticketId);
        if (ticket == null) {
            throw new IllegalArgumentException("Ticket not found: " + ticketId.id());
        }
        ImmutableList<String> invalid =
                urls.stream().filter(url -> !IssueLink.isValid(url)).collect(toImmutableList());
        int withCredentials =
                (int) invalid.stream().filter(IssueLink::carriesCredentials).count();
        int tooLong = (int) invalid.stream()
                .filter(url -> !IssueLink.carriesCredentials(url) && url.length() > IssueLink.MAX_URL_LENGTH)
                .count();
        // Echoed back to the user, so never a line carrying a credential, and never one too long to read.
        ImmutableList<String> ignored = invalid.stream()
                .filter(url -> !IssueLink.carriesCredentials(url) && url.length() <= IssueLink.MAX_URL_LENGTH)
                .collect(toImmutableList());
        // Keep the saved links within the box they are shown in again, one per line.
        ImmutableSet.Builder<String> validBuilder = ImmutableSet.builder();
        ImmutableList.Builder<String> overflowBuilder = ImmutableList.builder();
        int boxLength = 0;
        for (String url : urls.stream().filter(IssueLink::isValid).distinct().toList()) {
            int lineLength = (boxLength == 0 ? 0 : 1) + url.length();
            if (boxLength + lineLength <= IssueLinksViewMapper.MAX_INPUT_LENGTH) {
                validBuilder.add(url);
                boxLength += lineLength;
            } else {
                overflowBuilder.add(url);
            }
        }
        ImmutableSet<String> valid = validBuilder.build();
        ImmutableList<String> overflow = overflowBuilder.build();
        ImmutableSet<String> added = repository.replace(ticketId, valid);
        log.atInfo()
                .addKeyValue("ticketId", ticketId.id())
                .addKeyValue("linkCount", valid.size())
                .addKeyValue("addedCount", added.size())
                .addKeyValue("ignoredCount", ignored.size())
                .addKeyValue("credentialCount", withCredentials)
                .addKeyValue("tooLongCount", tooLong)
                .addKeyValue("overflowCount", overflow.size())
                .log("Ticket issue links updated");

        refreshTicketCard(ticket);
        if (notifyThread && !added.isEmpty()) {
            announce(ticket, added);
        }
        if (!ignored.isEmpty() || withCredentials > 0 || tooLong > 0 || !overflow.isEmpty()) {
            reportSkipped(ticket, ignored, withCredentials, tooLong, overflow, userId);
        }
    }

    private void refreshTicketCard(Ticket ticket) {
        TicketId ticketId = Objects.requireNonNull(ticket.id());
        if (ticket.createdMessageTs() == null) {
            log.atInfo().addKeyValue("ticketId", ticketId.id()).log("Ticket has no card to refresh with issue links");
            return;
        }
        try {
            ticketSlackService.editTicketForm(
                    new MessageRef(ticket.createdMessageTs(), ticket.channelId()),
                    new TicketCreatedMessage(
                            ticketId,
                            ticket.status(),
                            ticket.statusLog().getLast().date(),
                            repository.findByTicketId(ticketId).stream()
                                    .map(IssueLink::of)
                                    .collect(toImmutableList())));
        } catch (RuntimeException e) {
            log.atWarn()
                    .setCause(e)
                    .addKeyValue("ticketId", ticketId.id())
                    .log("Could not refresh the ticket card with its issue links");
        }
    }

    /**
     * Tells {@code userId}, in the ticket's thread and only them, that their links couldn't be saved, so they can try
     * again. Used when saving fails after the Link Issues modal has already closed.
     */
    public void reportNotSaved(TicketId ticketId, String userId) {
        tellUser(
                ticketId,
                userId,
                ":warning: Your issue links couldn't be saved. Please open Link Issues and try again.",
                "Could not tell the user their issue links weren't saved");
    }

    /** Tells {@code userId}, in the ticket's thread and only them, that they may not link issues on the ticket. */
    public void reportNotPermitted(TicketId ticketId, String userId) {
        tellUser(
                ticketId,
                userId,
                ":red_circle: Only support engineers and the teams this ticket is escalated to can link issues.",
                "Could not tell the user they may not link issues");
    }

    private void tellUser(TicketId ticketId, String userId, String text, String failureLog) {
        try {
            Ticket ticket = ticketRepository.findTicketById(ticketId);
            if (ticket == null) {
                log.atWarn().addKeyValue("ticketId", ticketId.id()).log(failureLog + ": no such ticket");
                return;
            }
            postEphemeral(ticket, userId, text);
        } catch (RuntimeException e) {
            log.atWarn().setCause(e).addKeyValue("ticketId", ticketId.id()).log(failureLog);
        }
    }

    private void reportSkipped(
            Ticket ticket,
            ImmutableList<String> ignored,
            int withCredentials,
            int tooLong,
            ImmutableList<String> overflow,
            String userId) {
        StringBuilder text = new StringBuilder(":warning:");
        if (!ignored.isEmpty()) {
            text.append(" These aren't links, so they weren't saved: ")
                    .append(inlineCode(ignored))
                    .append(". Paste the full issue URL, starting with https://.");
        }
        if (withCredentials > 0) {
            text.append(
                            withCredentials == 1
                                    ? " One link has a user name, password or token in it, so it wasn't saved."
                                    : " " + withCredentials
                                            + " links have a user name, password or token in them, so they weren't saved.")
                    .append(" Paste the issue link without it.");
        }
        if (tooLong > 0) {
            text.append(
                    tooLong == 1
                            ? " One link is longer than " + IssueLink.MAX_URL_LENGTH
                                    + " characters, so it wasn't saved."
                            : " " + tooLong + " links are longer than " + IssueLink.MAX_URL_LENGTH
                                    + " characters, so they weren't saved.");
        }
        if (!overflow.isEmpty()) {
            text.append(" A ticket's links can't be longer than ")
                    .append(IssueLinksViewMapper.MAX_INPUT_LENGTH)
                    .append(" characters in all, so these weren't saved: ")
                    .append(inlineCode(overflow))
                    .append(".");
        }
        try {
            postEphemeral(ticket, userId, text.toString());
        } catch (RuntimeException e) {
            log.atWarn()
                    .setCause(e)
                    .addKeyValue("ticketId", Objects.requireNonNull(ticket.id()).id())
                    .log("Could not tell the user which issue link lines were ignored");
        }
    }

    private void postEphemeral(Ticket ticket, String userId, String text) {
        slackClient.postEphemeralMessage(SlackPostEphemeralMessageRequest.builder()
                .message(SimpleSlackMessage.builder().text(text).build())
                .channel(ticket.channelId())
                .threadTs(ticket.queryTs())
                .userId(userId)
                .build());
    }

    private static String inlineCode(ImmutableList<String> lines) {
        return lines.stream()
                .map(line -> "`"
                        + line.replace("`", "'")
                                .replace("&", "&amp;")
                                .replace("<", "&lt;")
                                .replace(">", "&gt;") + "`")
                .collect(Collectors.joining(", "));
    }

    private void announce(Ticket ticket, ImmutableSet<String> added) {
        String links = added.stream().map(url -> IssueLink.of(url).slackLink()).collect(Collectors.joining(", "));
        String text = ":link: This request is now tracked in " + links + ". Follow it there for progress.";
        try {
            slackClient.postMessage(new SlackPostMessageRequest(
                    SimpleSlackMessage.builder().text(text).build(), ticket.channelId(), ticket.queryTs()));
        } catch (RuntimeException e) {
            log.atWarn()
                    .setCause(e)
                    .addKeyValue("ticketId", Objects.requireNonNull(ticket.id()).id())
                    .log("Could not post the newly linked issues in the thread");
        }
    }
}
