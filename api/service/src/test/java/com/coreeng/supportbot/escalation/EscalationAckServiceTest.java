package com.coreeng.supportbot.escalation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.coreeng.supportbot.escalation.EscalationAckRepository.AckCandidate;
import com.coreeng.supportbot.slack.MessageTs;
import com.coreeng.supportbot.slack.SlackId;
import com.coreeng.supportbot.slack.client.SlackClient;
import com.coreeng.supportbot.teams.PlatformTeam;
import com.coreeng.supportbot.teams.PlatformTeamsService;
import com.google.common.collect.ImmutableList;
import com.slack.api.model.User;
import java.time.Instant;
import java.util.HashSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class EscalationAckServiceTest {
    private static final String CHANNEL = "C123";
    private static final MessageTs THREAD = MessageTs.of("1000.000100");
    private static final String USER = "U123";
    private static final String EMAIL = "user@example.com";
    private static final Instant OPENED = Instant.parse("2001-01-08T10:00:00Z");

    @Mock
    private EscalationAckRepository repository;

    @Mock
    private SlackClient slackClient;

    @Mock
    private PlatformTeamsService platformTeamsService;

    private EscalationAckService service;

    @BeforeEach
    void setUp() {
        service = new EscalationAckService(repository, slackClient, platformTeamsService);
    }

    @Test
    void aReplyFromTheEscalatedTeamAcknowledges() {
        AckCandidate candidate = candidate(1, "team-a");
        when(repository.findAckableInThread(CHANNEL, THREAD)).thenReturn(ImmutableList.of(candidate));
        memberOf("team-a", "team-b");
        Instant at = OPENED.plusSeconds(60);

        service.recordReply(CHANNEL, THREAD, USER, at);

        verify(repository).markAcknowledged(new EscalationId(1), at);
    }

    @Test
    void aReplyFromAnotherTeamIsIgnored() {
        when(repository.findAckableInThread(CHANNEL, THREAD)).thenReturn(ImmutableList.of(candidate(1, "team-a")));
        memberOf("team-b");

        service.recordReply(CHANNEL, THREAD, USER, OPENED.plusSeconds(60));

        verify(repository, never()).markAcknowledged(any(), any());
    }

    @Test
    void aReplyBeforeTheEscalationOpenedIsIgnored() {
        when(repository.findAckableInThread(CHANNEL, THREAD)).thenReturn(ImmutableList.of(candidate(1, "team-a")));
        memberOf("team-a");

        service.recordReply(CHANNEL, THREAD, USER, OPENED.minusSeconds(1));
        service.recordReply(CHANNEL, THREAD, USER, OPENED);

        verify(repository, never()).markAcknowledged(any(), any());
    }

    @Test
    void onlyTheMatchingTeamsEscalationsInTheThreadAreAcknowledged() {
        when(repository.findAckableInThread(CHANNEL, THREAD))
                .thenReturn(ImmutableList.of(candidate(1, "team-a"), candidate(2, "team-b")));
        memberOf("team-b");
        Instant at = OPENED.plusSeconds(60);

        service.recordReply(CHANNEL, THREAD, USER, at);

        verify(repository).markAcknowledged(new EscalationId(2), at);
        verify(repository, never()).markAcknowledged(new EscalationId(1), at);
    }

    @Test
    void noCandidatesSkipsTheMembershipLookup() {
        when(repository.findAckableInThread(CHANNEL, THREAD)).thenReturn(ImmutableList.of());

        service.recordReply(CHANNEL, THREAD, USER, OPENED.plusSeconds(60));

        verifyNoInteractions(slackClient, platformTeamsService);
    }

    @Test
    void aReactionLooksUpTheReactedMessage() {
        MessageTs notice = MessageTs.of("1000.000200");
        when(repository.findAckableByMessage(CHANNEL, notice)).thenReturn(ImmutableList.of(candidate(1, "team-a")));
        memberOf("team-a");
        Instant at = OPENED.plusSeconds(60);

        service.recordReaction(CHANNEL, notice, USER, at);

        verify(repository).markAcknowledged(new EscalationId(1), at);
    }

    @Test
    void aUserWhoseMembershipCannotBeResolvedHasNoTeams() {
        when(slackClient.getUserById(SlackId.user(USER))).thenThrow(new IllegalStateException("boom"));

        assertThat(service.teamCodesOf(USER)).isEmpty();
    }

    @Test
    void aUserWithNoEmailHasNoTeams() {
        User user = new User();
        user.setProfile(new User.Profile());
        when(slackClient.getUserById(SlackId.user(USER))).thenReturn(user);

        assertThat(service.teamCodesOf(USER)).isEmpty();
        verifyNoInteractions(platformTeamsService);
    }

    private void memberOf(String... teamCodes) {
        User.Profile profile = new User.Profile();
        profile.setEmail(EMAIL);
        User user = new User();
        user.setProfile(profile);
        when(slackClient.getUserById(SlackId.user(USER))).thenReturn(user);
        ImmutableList.Builder<PlatformTeam> teams = ImmutableList.builder();
        for (String code : teamCodes) {
            // The name differs from the code, so matching on the wrong one fails.
            teams.add(new PlatformTeam("Name of " + code, code, new HashSet<>(), new HashSet<>()));
        }
        when(platformTeamsService.listTeamsByUserEmail(EMAIL)).thenReturn(teams.build());
    }

    private static AckCandidate candidate(long id, String team) {
        return new AckCandidate(new EscalationId(id), team, CHANNEL, THREAD, MessageTs.of("1000.000200"), OPENED);
    }
}
