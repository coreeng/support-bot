package com.coreeng.supportbot.escalation;

import com.coreeng.supportbot.escalation.EscalationAckRepository.AckCandidate;
import com.coreeng.supportbot.slack.MessageTs;
import com.coreeng.supportbot.slack.SlackId;
import com.coreeng.supportbot.slack.client.SlackClient;
import com.coreeng.supportbot.teams.PlatformTeam;
import com.coreeng.supportbot.teams.PlatformTeamsService;
import com.google.common.collect.ImmutableSet;
import com.slack.api.model.User;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Records when the escalated team first responded to a manual escalation.
 *
 * <p>The response is a thread reply, or a reaction on the thread root or the escalation notice, from a member of the
 * platform team whose code is the escalation's team. Only the first one is kept. See ADR-014.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class EscalationAckService {
    private final EscalationAckRepository repository;
    private final SlackClient slackClient;
    private final PlatformTeamsService platformTeamsService;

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
            if (!teamCodes.contains(candidate.team()) || !at.isAfter(candidate.openedAt())) {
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
                    .log("Could not resolve team membership for escalation acknowledgement");
            return ImmutableSet.of();
        }
    }
}
