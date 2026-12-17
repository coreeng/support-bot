package com.coreeng.supportbot.issuelink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.coreeng.supportbot.ticket.TicketId;
import com.coreeng.supportbot.ticket.TicketStatus;
import com.google.common.collect.ImmutableList;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class IssueLinkControllerTest {
    private static final Instant LINKED = Instant.parse("2026-01-03T09:00:00Z");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-10T12:00:00Z"), ZoneOffset.UTC);

    @Mock
    private IssueLinkService issueLinkService;

    private IssueLinkController controller;

    @BeforeEach
    void setUp() {
        controller = new IssueLinkController(issueLinkService, CLOCK);
    }

    @Test
    void listsTheIssuesLinkedWithinTheDatesWithTheirLabelsAndTickets() {
        LinkedIssue.LinkedTicket ticket = new LinkedIssue.LinkedTicket(
                new TicketId(7), TicketStatus.closed, "team-a", LINKED, ImmutableList.of("escalation-a"));
        when(issueLinkService.listIssues(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 7)))
                .thenReturn(ImmutableList.of(new LinkedIssue(
                        IssueLink.of("https://github.com/org/repo/issues/1"), LINKED, ImmutableList.of(ticket))));

        var body = controller
                .list(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 7))
                .getBody();

        assertThat(body)
                .containsExactly(new IssueLinkController.LinkedIssueUI(
                        "https://github.com/org/repo/issues/1", "org/repo#1", LINKED, ImmutableList.of(ticket)));
    }

    @Test
    void defaultsToTheLastWeekWhenNoDatesAreGiven() {
        when(issueLinkService.listIssues(LocalDate.of(2026, 1, 4), LocalDate.of(2026, 1, 10)))
                .thenReturn(ImmutableList.of());

        assertThat(controller.list(null, null).getBody()).isEmpty();
    }

    @Test
    void servesAYearCountingBothEnds() {
        when(issueLinkService.listIssues(LocalDate.of(2025, 1, 10), LocalDate.of(2026, 1, 10)))
                .thenReturn(ImmutableList.of());

        assertThat(controller
                        .list(LocalDate.of(2025, 1, 10), LocalDate.of(2026, 1, 10))
                        .getBody())
                .isEmpty();
    }

    @Test
    void refusesARangeLongerThanAYear() {
        assertThatThrownBy(() -> controller.list(LocalDate.of(2025, 1, 9), LocalDate.of(2026, 1, 10)))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
        verifyNoInteractions(issueLinkService);
    }

    @Test
    void refusesAReversedRange() {
        assertThatThrownBy(() -> controller.list(LocalDate.of(2026, 1, 7), LocalDate.of(2026, 1, 1)))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
        verifyNoInteractions(issueLinkService);
    }
}
