package com.coreeng.supportbot.ticket.rest;

import static com.google.common.collect.ImmutableList.toImmutableList;

import com.coreeng.supportbot.analysis.AnalysisRepository;
import com.coreeng.supportbot.config.TicketAssignmentProps;
import com.coreeng.supportbot.escalation.rest.EscalationUIMapper;
import com.coreeng.supportbot.issuelink.IssueLink;
import com.coreeng.supportbot.issuelink.IssueLinkRepository;
import com.coreeng.supportbot.slack.SlackException;
import com.coreeng.supportbot.slack.SlackId;
import com.coreeng.supportbot.slack.client.SlackClient;
import com.coreeng.supportbot.slack.client.SlackGetMessageByTsRequest;
import com.coreeng.supportbot.teams.SupportTeamService;
import com.coreeng.supportbot.teams.TeamMemberFetcher;
import com.coreeng.supportbot.teams.TeamService;
import com.coreeng.supportbot.teams.rest.TeamUI;
import com.coreeng.supportbot.teams.rest.TeamUIMapper;
import com.coreeng.supportbot.ticket.DetailedTicket;
import com.coreeng.supportbot.ticket.TicketId;
import com.coreeng.supportbot.ticket.TicketTeam;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class TicketUIMapper {
    private final AnalysisRepository analysisRepository;
    private final EscalationUIMapper escalationUIMapper;
    private final SlackClient slackClient;
    private final TeamService teamService;
    private final TeamUIMapper teamUIMapper;
    private final SupportTeamService supportTeamService;
    private final TicketAssignmentProps assignmentProps;
    private final IssueLinkRepository issueLinkRepository;

    public TicketUI mapToUI(DetailedTicket ticket) {
        return mapToUI(ticket, null);
    }

    public TicketUI mapToUI(DetailedTicket ticket, @Nullable String queryText) {
        TicketId ticketId = Objects.requireNonNull(ticket.ticket().id());
        String summary = analysisRepository.findSummaryByTicketId(ticketId);
        return mapToUIInternal(ticket, queryText, summary, issueLinkRepository.findByTicketId(ticketId));
    }

    /** Maps a batch of tickets, pre-fetching summaries and issue links to avoid N+1 queries. */
    public ImmutableList<TicketUI> mapToUIList(ImmutableList<DetailedTicket> tickets) {
        ImmutableList<TicketId> ticketIds =
                tickets.stream().map(dt -> dt.ticket().id()).collect(toImmutableList());
        ImmutableMap<TicketId, String> summaries = analysisRepository.findSummariesByTicketIds(ticketIds);
        ImmutableMap<TicketId, ImmutableList<String>> issueLinks = issueLinkRepository.findByTicketIds(ticketIds);
        return tickets.stream()
                .map(ticket -> mapToUIInternal(
                        ticket,
                        null,
                        summaries.get(ticket.ticket().id()),
                        issueLinks.getOrDefault(ticket.ticket().id(), ImmutableList.of())))
                .collect(toImmutableList());
    }

    private TicketUI mapToUIInternal(
            DetailedTicket ticket,
            @Nullable String queryText,
            @Nullable String summary,
            ImmutableList<String> issueLinkUrls) {
        String permalink = queryText != null ? resolveQueryPermalink(ticket) : null;
        return TicketUI.builder()
                .id(Objects.requireNonNull(ticket.ticket().id()))
                .query(new TicketUI.Query(
                        permalink,
                        ticket.ticket().queryTs().getDate(),
                        ticket.ticket().queryTs(),
                        queryText))
                .formMessage(new TicketUI.FormMessage(ticket.ticket().createdMessageTs()))
                .channelId(ticket.ticket().channelId())
                .status(ticket.ticket().status())
                .team(
                        switch (ticket.ticket().team()) {
                            case null -> null;
                            case TicketTeam.UnknownTeam _ ->
                                new TeamUI(
                                        TicketTeam.NOT_A_TENANT_CODE, TicketTeam.NOT_A_TENANT_CODE, ImmutableList.of());
                            case TicketTeam.KnownTeam k -> mapKnownTeamToUI(k.code());
                        })
                .impact(ticket.ticket().impact())
                .summary(summary)
                .tags(ticket.ticket().tags())
                .logs(ticket.ticket().statusLog().stream()
                        .map(s -> new TicketUI.Log(
                                s.date(),
                                switch (s.status()) {
                                    case opened -> TicketUI.LogEvent.opened;
                                    case stale -> TicketUI.LogEvent.stale;
                                    case closed -> TicketUI.LogEvent.closed;
                                }))
                        .collect(toImmutableList()))
                .escalated(ticket.escalated())
                .escalations(
                        ticket.escalations().isEmpty()
                                ? ImmutableList.of()
                                : ticket.escalations().stream()
                                        .map(escalationUIMapper::mapToUI)
                                        .collect(toImmutableList()))
                .ratingSubmitted(ticket.ticket().ratingSubmitted())
                .assignedTo(getAssigneeEmail(ticket.ticket().assignedTo()))
                .issueLinks(issueLinkUrls.stream().map(IssueLink::of).collect(toImmutableList()))
                .build();
    }

    private TeamUI mapKnownTeamToUI(String code) {
        return teamUIMapper.mapToUI(teamService.resolveForDisplay(code));
    }

    @Nullable private String resolveQueryPermalink(DetailedTicket ticket) {
        try {
            return slackClient.getPermalink(new SlackGetMessageByTsRequest(
                    ticket.ticket().channelId(), ticket.ticket().queryTs()));
        } catch (SlackException ex) {
            log.atError()
                    .setCause(ex)
                    .addKeyValue("ticketId", ticket.ticket().id())
                    .addKeyValue("channelId", ticket.ticket().channelId())
                    .addKeyValue("queryTs", ticket.ticket().queryTs())
                    .log("Failed to resolve query permalink from Slack");
            return null;
        }
    }

    @Nullable private String getAssigneeEmail(SlackId.@Nullable User assignedToUserId) {
        if (assignedToUserId == null || !assignmentProps.enabled()) {
            return null;
        }

        // Stream operations with orElse(null) are safe - if user not found, returns null gracefully
        return supportTeamService.members().stream()
                .filter(member -> assignedToUserId.equals(member.slackId()))
                .findFirst()
                .map(TeamMemberFetcher.TeamMember::email)
                .orElse(null);
    }
}
