package com.coreeng.supportbot.issuelink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.coreeng.supportbot.escalation.Escalation;
import com.coreeng.supportbot.escalation.EscalationAckService;
import com.coreeng.supportbot.escalation.EscalationQueryService;
import com.coreeng.supportbot.escalation.EscalationStatus;
import com.coreeng.supportbot.rbac.RbacService;
import com.coreeng.supportbot.slack.MessageRef;
import com.coreeng.supportbot.slack.MessageTs;
import com.coreeng.supportbot.slack.SlackException;
import com.coreeng.supportbot.slack.SlackId;
import com.coreeng.supportbot.slack.client.SlackClient;
import com.coreeng.supportbot.slack.client.SlackPostEphemeralMessageRequest;
import com.coreeng.supportbot.slack.client.SlackPostMessageRequest;
import com.coreeng.supportbot.ticket.Ticket;
import com.coreeng.supportbot.ticket.TicketCreatedMessage;
import com.coreeng.supportbot.ticket.TicketId;
import com.coreeng.supportbot.ticket.TicketRepository;
import com.coreeng.supportbot.ticket.TicketStatus;
import com.coreeng.supportbot.ticket.slack.TicketSlackService;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class IssueLinkServiceTest {
    private static final String USER = "U123";
    private static final TicketId TICKET_ID = new TicketId(42);
    private static final String ISSUE_A = "https://github.com/org/repo/issues/1";
    private static final String ISSUE_B = "https://example.com/browse/KEY-2";
    private static final Instant CLOSED_AT = Instant.parse("2026-01-02T10:00:00Z");

    @Mock
    private IssueLinkRepository repository;

    @Mock
    private TicketRepository ticketRepository;

    @Mock
    private EscalationQueryService escalationQueryService;

    @Mock
    private EscalationAckService escalationAckService;

    @Mock
    private RbacService rbacService;

    @Mock
    private TicketSlackService ticketSlackService;

    @Mock
    private SlackClient slackClient;

    private IssueLinkService service;

    @BeforeEach
    void setUp() {
        service = new IssueLinkService(
                repository,
                ticketRepository,
                escalationQueryService,
                escalationAckService,
                rbacService,
                ticketSlackService,
                slackClient);
    }

    @Test
    void supportEngineersCanLink() {
        when(rbacService.isSupportBySlackId(SlackId.user(USER))).thenReturn(true);

        assertThat(service.canLink(USER, TICKET_ID)).isTrue();
        verifyNoInteractions(escalationQueryService, escalationAckService);
    }

    @Test
    void membersOfAnEscalatedTeamCanLink() {
        when(rbacService.isSupportBySlackId(SlackId.user(USER))).thenReturn(false);
        when(escalationQueryService.listByTicketId(TICKET_ID))
                .thenReturn(ImmutableList.of(escalation("team-a"), escalation(null), escalation("team-b")));
        when(escalationAckService.isEscalatedTeamMember("team-a", USER)).thenReturn(false);
        when(escalationAckService.isEscalatedTeamMember("team-b", USER)).thenReturn(true);

        assertThat(service.canLink(USER, TICKET_ID)).isTrue();
    }

    @Test
    void othersCannotLink() {
        when(rbacService.isSupportBySlackId(SlackId.user(USER))).thenReturn(false);
        when(escalationQueryService.listByTicketId(TICKET_ID)).thenReturn(ImmutableList.of(escalation("team-a")));
        when(escalationAckService.isEscalatedTeamMember("team-a", USER)).thenReturn(false);

        assertThat(service.canLink(USER, TICKET_ID)).isFalse();
    }

    @Test
    void nobodyOutsideSupportCanLinkATicketThatWasNeverEscalated() {
        when(rbacService.isSupportBySlackId(SlackId.user(USER))).thenReturn(false);
        when(escalationQueryService.listByTicketId(TICKET_ID)).thenReturn(ImmutableList.of());

        assertThat(service.canLink(USER, TICKET_ID)).isFalse();
    }

    @Test
    void replaceRefreshesTheCardWithTheCurrentLinks() {
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(ticket(MessageTs.of("100.000002")));
        when(repository.replace(TICKET_ID, ImmutableSet.of(ISSUE_A, ISSUE_B))).thenReturn(ImmutableSet.of(ISSUE_B));
        when(repository.findByTicketId(TICKET_ID)).thenReturn(ImmutableList.of(ISSUE_A, ISSUE_B));

        service.replace(TICKET_ID, List.of(ISSUE_A, ISSUE_B), false, USER);

        ArgumentCaptor<TicketCreatedMessage> card = ArgumentCaptor.captor();
        verify(ticketSlackService)
                .editTicketForm(
                        org.mockito.ArgumentMatchers.eq(new MessageRef(MessageTs.of("100.000002"), "C1")),
                        card.capture());
        assertThat(card.getValue())
                .isEqualTo(new TicketCreatedMessage(
                        TICKET_ID,
                        TicketStatus.closed,
                        CLOSED_AT,
                        ImmutableList.of(IssueLink.of(ISSUE_A), IssueLink.of(ISSUE_B))));
        verify(slackClient, never()).postMessage(any());
    }

    @Test
    void notifyPostsOneReplyListingOnlyTheAddedLinks() {
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(ticket(MessageTs.of("100.000002")));
        when(repository.replace(TICKET_ID, ImmutableSet.of(ISSUE_A, ISSUE_B))).thenReturn(ImmutableSet.of(ISSUE_B));
        when(repository.findByTicketId(TICKET_ID)).thenReturn(ImmutableList.of(ISSUE_A, ISSUE_B));

        service.replace(TICKET_ID, List.of(ISSUE_A, ISSUE_B), true, USER);

        ArgumentCaptor<SlackPostMessageRequest> post = ArgumentCaptor.captor();
        verify(slackClient).postMessage(post.capture());
        assertThat(post.getValue().channel()).isEqualTo("C1");
        assertThat(post.getValue().threadTs()).isEqualTo(MessageTs.of("100.000001"));
        assertThat(post.getValue().message().getText())
                .isEqualTo(
                        ":link: This request is now tracked in <" + ISSUE_B + "|KEY-2>. Follow it there for progress.");
    }

    @Test
    void notifyPostsNothingWhenNoLinkWasAdded() {
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(ticket(MessageTs.of("100.000002")));
        when(repository.replace(TICKET_ID, ImmutableSet.of())).thenReturn(ImmutableSet.of());
        when(repository.findByTicketId(TICKET_ID)).thenReturn(ImmutableList.of());

        service.replace(TICKET_ID, List.of(), true, USER);

        verify(slackClient, never()).postMessage(any());
    }

    @Test
    void linksAreKeptWhenSlackFails() {
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(ticket(MessageTs.of("100.000002")));
        when(repository.replace(TICKET_ID, ImmutableSet.of(ISSUE_A))).thenReturn(ImmutableSet.of(ISSUE_A));
        when(repository.findByTicketId(TICKET_ID)).thenReturn(ImmutableList.of(ISSUE_A));
        org.mockito.Mockito.doThrow(new SlackException(new RuntimeException("boom")))
                .when(ticketSlackService)
                .editTicketForm(any(), any());
        when(slackClient.postMessage(any())).thenThrow(new SlackException(new RuntimeException("boom")));

        service.replace(TICKET_ID, List.of(ISSUE_A), true, USER);

        verify(repository).replace(TICKET_ID, ImmutableSet.of(ISSUE_A));
    }

    @Test
    void aTicketWithoutACardIsStillLinked() {
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(ticket(null));
        when(repository.replace(TICKET_ID, ImmutableSet.of(ISSUE_A))).thenReturn(ImmutableSet.of(ISSUE_A));

        service.replace(TICKET_ID, List.of(ISSUE_A), false, USER);

        verifyNoInteractions(ticketSlackService);
    }

    @Test
    void linesThatAreNotLinksAreSkippedAndReportedToTheUserOnly() {
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(ticket(MessageTs.of("100.000002")));
        when(repository.replace(TICKET_ID, ImmutableSet.of(ISSUE_A))).thenReturn(ImmutableSet.of(ISSUE_A));
        when(repository.findByTicketId(TICKET_ID)).thenReturn(ImmutableList.of(ISSUE_A));

        service.replace(TICKET_ID, List.of("org/repo#12", ISSUE_A), false, USER);

        ArgumentCaptor<SlackPostEphemeralMessageRequest> ephemeral = ArgumentCaptor.captor();
        verify(slackClient).postEphemeralMessage(ephemeral.capture());
        assertThat(ephemeral.getValue().userId()).isEqualTo(USER);
        assertThat(ephemeral.getValue().channel()).isEqualTo("C1");
        assertThat(ephemeral.getValue().threadTs()).isEqualTo(MessageTs.of("100.000001"));
        assertThat(ephemeral.getValue().message().getText()).contains("`org/repo#12`");
        verify(slackClient, never()).postMessage(any());
    }

    @Test
    void linksPastTheBoxLengthAreSkippedAndReported() {
        String longLink = "https://example.com/" + "x".repeat(2000);
        String tooMuch = "https://example.com/" + "y".repeat(1500);
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(ticket(MessageTs.of("100.000002")));
        when(repository.replace(TICKET_ID, ImmutableSet.of(longLink, ISSUE_A))).thenReturn(ImmutableSet.of());
        when(repository.findByTicketId(TICKET_ID)).thenReturn(ImmutableList.of(longLink, ISSUE_A));

        service.replace(TICKET_ID, List.of(longLink, tooMuch, ISSUE_A), false, USER);

        verify(repository).replace(TICKET_ID, ImmutableSet.of(longLink, ISSUE_A));
        ArgumentCaptor<SlackPostEphemeralMessageRequest> ephemeral = ArgumentCaptor.captor();
        verify(slackClient).postEphemeralMessage(ephemeral.capture());
        assertThat(ephemeral.getValue().message().getText())
                .contains("3000 characters")
                .contains("`" + tooMuch + "`")
                .doesNotContain("aren't links");
    }

    @Test
    void nothingIsReportedWhenEveryLineIsALink() {
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(ticket(MessageTs.of("100.000002")));
        when(repository.replace(TICKET_ID, ImmutableSet.of(ISSUE_A))).thenReturn(ImmutableSet.of());
        when(repository.findByTicketId(TICKET_ID)).thenReturn(ImmutableList.of(ISSUE_A));

        service.replace(TICKET_ID, List.of(ISSUE_A), true, USER);

        verify(slackClient, never()).postEphemeralMessage(any());
    }

    @Test
    void linksCarryingACredentialAreSkippedAndReportedWithoutRepeatingIt() {
        String withToken = "https://example.com/issues/7?token=s3cr3t";
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(ticket(MessageTs.of("100.000002")));
        when(repository.replace(TICKET_ID, ImmutableSet.of(ISSUE_A))).thenReturn(ImmutableSet.of());
        when(repository.findByTicketId(TICKET_ID)).thenReturn(ImmutableList.of(ISSUE_A));

        service.replace(TICKET_ID, List.of(withToken, ISSUE_A), false, USER);

        verify(repository).replace(TICKET_ID, ImmutableSet.of(ISSUE_A));
        ArgumentCaptor<SlackPostEphemeralMessageRequest> ephemeral = ArgumentCaptor.captor();
        verify(slackClient).postEphemeralMessage(ephemeral.capture());
        assertThat(ephemeral.getValue().userId()).isEqualTo(USER);
        assertThat(ephemeral.getValue().message().getText())
                .contains("One link has a user name, password or token in it")
                .doesNotContain("s3cr3t")
                .doesNotContain("aren't links");
    }

    @Test
    void overLongLinksAreSkippedAndReportedWithoutRepeatingThem() {
        String overLong = "https://example.com/" + "z".repeat(IssueLink.MAX_URL_LENGTH);
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(ticket(MessageTs.of("100.000002")));
        when(repository.replace(TICKET_ID, ImmutableSet.of(ISSUE_A))).thenReturn(ImmutableSet.of());
        when(repository.findByTicketId(TICKET_ID)).thenReturn(ImmutableList.of(ISSUE_A));

        service.replace(TICKET_ID, List.of(overLong, ISSUE_A), false, USER);

        verify(repository).replace(TICKET_ID, ImmutableSet.of(ISSUE_A));
        ArgumentCaptor<SlackPostEphemeralMessageRequest> ephemeral = ArgumentCaptor.captor();
        verify(slackClient).postEphemeralMessage(ephemeral.capture());
        assertThat(ephemeral.getValue().message().getText())
                .contains("One link is longer than " + IssueLink.MAX_URL_LENGTH + " characters")
                .doesNotContain("zzzz")
                .doesNotContain("aren't links");
    }

    @Test
    void aMalformedLinkCarryingATokenIsNotRepeatedBack() {
        String malformed = "https://example.com/a{b}?access_token=s3cr3t";
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(ticket(MessageTs.of("100.000002")));
        when(repository.replace(TICKET_ID, ImmutableSet.of(ISSUE_A))).thenReturn(ImmutableSet.of());
        when(repository.findByTicketId(TICKET_ID)).thenReturn(ImmutableList.of(ISSUE_A));

        service.replace(TICKET_ID, List.of(malformed, ISSUE_A), false, USER);

        ArgumentCaptor<SlackPostEphemeralMessageRequest> ephemeral = ArgumentCaptor.captor();
        verify(slackClient).postEphemeralMessage(ephemeral.capture());
        assertThat(ephemeral.getValue().message().getText())
                .contains("user name, password or token")
                .doesNotContain("s3cr3t");
    }

    @Test
    void reportNotSavedTellsOnlyTheUserInTheThread() {
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(ticket(MessageTs.of("100.000002")));

        service.reportNotSaved(TICKET_ID, USER);

        ArgumentCaptor<SlackPostEphemeralMessageRequest> ephemeral = ArgumentCaptor.captor();
        verify(slackClient).postEphemeralMessage(ephemeral.capture());
        assertThat(ephemeral.getValue().userId()).isEqualTo(USER);
        assertThat(ephemeral.getValue().channel()).isEqualTo("C1");
        assertThat(ephemeral.getValue().threadTs()).isEqualTo(MessageTs.of("100.000001"));
        assertThat(ephemeral.getValue().message().getText()).contains("couldn't be saved");
        verify(slackClient, never()).postMessage(any());
    }

    @Test
    void reportNotPermittedTellsOnlyTheUser() {
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(ticket(MessageTs.of("100.000002")));

        service.reportNotPermitted(TICKET_ID, USER);

        ArgumentCaptor<SlackPostEphemeralMessageRequest> ephemeral = ArgumentCaptor.captor();
        verify(slackClient).postEphemeralMessage(ephemeral.capture());
        assertThat(ephemeral.getValue().userId()).isEqualTo(USER);
        assertThat(ephemeral.getValue().message().getText()).contains("Only support engineers");
    }

    @Test
    void reportingToTheUserNeverThrows() {
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(null);
        service.reportNotSaved(TICKET_ID, USER);

        when(ticketRepository.findTicketById(TICKET_ID)).thenThrow(new IllegalStateException("db down"));
        service.reportNotSaved(TICKET_ID, USER);

        verifyNoInteractions(slackClient);
    }

    @Test
    void replaceRejectsAnUnknownTicket() {
        when(ticketRepository.findTicketById(TICKET_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.replace(TICKET_ID, List.of(ISSUE_A), false, USER))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(repository);
    }

    private static Escalation escalation(@Nullable String team) {
        return Escalation.builder()
                .ticketId(TICKET_ID)
                .channelId("C1")
                .status(EscalationStatus.opened)
                .openedAt(Instant.now())
                .team(team)
                .build();
    }

    private static Ticket ticket(@Nullable MessageTs createdMessageTs) {
        return Ticket.builder()
                .id(TICKET_ID)
                .channelId("C1")
                .queryTs(MessageTs.of("100.000001"))
                .createdMessageTs(createdMessageTs)
                .status(TicketStatus.closed)
                .statusLog(ImmutableList.of(new Ticket.StatusLog(TicketStatus.closed, CLOSED_AT)))
                .lastInteractedAt(CLOSED_AT)
                .build();
    }
}
