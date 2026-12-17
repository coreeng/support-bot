package com.coreeng.supportbot.escalation;

import com.coreeng.supportbot.enums.EscalationTeam;
import com.coreeng.supportbot.enums.EscalationTeamsRegistry;
import com.coreeng.supportbot.escalation.EscalationAckRepository.AckCandidate;
import com.coreeng.supportbot.slack.MessageTs;
import com.coreeng.supportbot.slack.SlackId;
import com.coreeng.supportbot.slack.client.SlackClient;
import com.coreeng.supportbot.teams.PlatformTeam;
import com.coreeng.supportbot.teams.PlatformTeamsService;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.slack.api.model.User;
import java.time.Instant;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.Cache;
import org.springframework.stereotype.Service;

/**
 * Records when the escalated team first responded to a manual escalation.
 *
 * <p>The response is a thread reply, or a reaction on the thread root or the escalation notice, from a member of the
 * escalated team: someone in the platform team with the same code as the escalation team, or in the Slack group the
 * escalation mentions. Only the first one is kept. See ADR-014.
 *
 * <p>The same membership check, {@link #isEscalatedTeamMember}, also decides who outside support may link a ticket to
 * issues.
 */
@Service
@Slf4j
public class EscalationAckService {
    private final EscalationAckRepository repository;
    private final SlackClient slackClient;
    private final PlatformTeamsService platformTeamsService;
    private final EscalationTeamsRegistry escalationTeamsRegistry;
    private final Cache groupMembersCache;

    public EscalationAckService(
            EscalationAckRepository repository,
            SlackClient slackClient,
            PlatformTeamsService platformTeamsService,
            EscalationTeamsRegistry escalationTeamsRegistry,
            @Qualifier("escalation-group-members-cache") Cache groupMembersCache) {
        this.repository = repository;
        this.slackClient = slackClient;
        this.platformTeamsService = platformTeamsService;
        this.escalationTeamsRegistry = escalationTeamsRegistry;
        this.groupMembersCache = groupMembersCache;
    }

    public void recordReply(String channelId, MessageTs threadTs, String userId, Instant at) {
        acknowledge(repository.findAckableInThread(channelId, threadTs), userId, at);
    }

    public void recordReaction(String channelId, MessageTs messageTs, String userId, Instant at) {
        acknowledge(repository.findAckableByMessage(channelId, messageTs), userId, at);
    }

    /** Acknowledges each candidate the user's teams cover, if the response came after the escalation opened. */
    private void acknowledge(List<AckCandidate> candidates, String userId, Instant at) {
        if (candidates.isEmpty()) {
            return;
        }
        ImmutableSet<String> teamCodes = teamCodesOf(userId);
        for (AckCandidate candidate : candidates) {
            if (!at.isAfter(candidate.openedAt())) {
                continue;
            }
            if (!isEscalatedTeamMember(candidate.team(), teamCodes, userId)) {
                continue;
            }
            if (repository.markAcknowledged(candidate.id(), at)) {
                log.atInfo()
                        .addKeyValue("escalationId", candidate.id().id())
                        .addKeyValue("team", candidate.team())
                        .log("Escalation acknowledged");
            }
        }
    }

    /**
     * Whether the Slack user is a member of the escalation team: in the platform team with the same code, or in the
     * Slack group mentioned on escalations to the team. Shared by acknowledgements and the Link Issues permission. The
     * group's members are cached, so a change in the group can take a while to apply.
     */
    public boolean isEscalatedTeamMember(String teamCode, String userId) {
        return isEscalatedTeamMember(teamCode, teamCodesOf(userId), userId);
    }

    private boolean isEscalatedTeamMember(String teamCode, ImmutableSet<String> userTeamCodes, String userId) {
        return userTeamCodes.contains(teamCode) || isInSlackGroup(teamCode, userId);
    }

    /** The codes of the platform teams the Slack user belongs to; empty when they can't be resolved. */
    ImmutableSet<String> teamCodesOf(String userId) {
        try {
            User user = slackClient.getUserById(SlackId.user(userId));
            if (user == null || user.getProfile() == null) {
                return ImmutableSet.of();
            }
            String email = user.getProfile().getEmail();
            if (email == null || email.isBlank()) {
                return ImmutableSet.of();
            }
            return platformTeamsService.listTeamsByUserEmail(email).stream()
                    .map(PlatformTeam::code)
                    .collect(ImmutableSet.toImmutableSet());
        } catch (RuntimeException e) {
            log.atWarn()
                    .setCause(e)
                    .addKeyValue("userId", userId)
                    .log("Could not resolve the Slack user's team membership for an escalation team check");
            return ImmutableSet.of();
        }
    }

    /**
     * Whether the Slack user is in the Slack group mentioned on escalations to the team. The members are cached, so
     * this costs at most one Slack call per team while the cache holds them.
     */
    private boolean isInSlackGroup(String teamCode, String userId) {
        EscalationTeam team = escalationTeamsRegistry.findEscalationTeamByCode(teamCode);
        if (team == null) {
            return false;
        }
        String groupId = team.slackMentionId();
        try {
            ImmutableList<String> members =
                    groupMembersCache.get(groupId, () -> slackClient.getGroupMembers(SlackId.group(groupId)));
            return members != null && members.contains(userId);
        } catch (RuntimeException e) {
            log.atWarn()
                    .setCause(e)
                    .addKeyValue("team", teamCode)
                    .log("Could not fetch the escalation team's Slack group for an escalation team check");
            return false;
        }
    }
}
