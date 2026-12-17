package com.coreeng.supportbot;

import static com.coreeng.supportbot.testkit.UserRole.support;
import static org.assertj.core.api.Assertions.assertThat;

import com.coreeng.supportbot.testkit.FullSummaryFormSubmission;
import com.coreeng.supportbot.testkit.LinkIssuesFormSubmission;
import com.coreeng.supportbot.testkit.MessageTs;
import com.coreeng.supportbot.testkit.SupportBotClient;
import com.coreeng.supportbot.testkit.TestKit;
import com.coreeng.supportbot.testkit.TestKitExtension;
import com.coreeng.supportbot.testkit.Ticket;
import com.coreeng.supportbot.testkit.TicketByIdQuery;
import com.google.common.collect.ImmutableList;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

@ExtendWith(TestKitExtension.class)
public class IssueLinkTests {
    private TestKit testKit;
    private SupportBotClient supportBotClient;

    /** The issues this test links, registered before linking so they're removed even if the test fails. */
    private final List<String> linkedUrls = new ArrayList<>();

    @AfterEach
    void cleanUpLinkedIssues() {
        supportBotClient.test().cleanupIssues(linkedUrls);
    }

    @Test
    public void whenSupportLinksIssues_cardShowsThemThreadIsNotifiedAndLinksOutliveClosing() {
        // given
        TestKit.RoledTestKit asSupport = testKit.as(support);
        Ticket ticket =
                asSupport.ticket().create(t -> t.queryTs(MessageTs.now()).createdMessageTs(MessageTs.now()));

        // Issue numbers follow the ticket id, so reruns against the same database don't share issues.
        SupportBotClient.IssueLink trackerIssue =
                new SupportBotClient.IssueLink("https://example.com/browse/KEY-" + ticket.id(), "KEY-" + ticket.id());
        SupportBotClient.IssueLink githubIssue = new SupportBotClient.IssueLink(
                "https://github.com/org/repo/issues/" + ticket.id(), "org/repo#" + ticket.id());
        ImmutableList<SupportBotClient.IssueLink> links = ImmutableList.of(trackerIssue, githubIssue);
        links.forEach(link -> linkedUrls.add(link.url()));
        // Taken before linking, so a run that crosses midnight UTC still finds its links.
        LocalDate linkedFrom = LocalDate.now(ZoneOffset.UTC);

        // when: link two issues and ask to notify the thread
        var linkStubs = ticket.stubLinkIssuesFlow("link issues", links, links, MessageTs.now());
        ticket.openLinkIssuesAndSubmit(
                asSupport.slack(),
                "link issues",
                "link_issues_open",
                LinkIssuesFormSubmission.Values.builder()
                        .urls(ImmutableList.of(trackerIssue.url(), githubIssue.url()))
                        .notifyThread(true)
                        .build());

        // then: the card shows the "Tracked in" line and one thread reply lists the new links
        linkStubs.awaitAllCalled(Duration.ofSeconds(5));
        ticket.applyChangesLocally().linkIssues(links);

        // when: the ticket is closed
        FullSummaryFormSubmission.Values closeValues = FullSummaryFormSubmission.Values.builder()
                .status(Ticket.Status.closed)
                .team("connected-app")
                .tags(ImmutableList.of("networking"))
                .impact("bauBlocking")
                .build();
        var closeStubs = ticket.openSummaryAndSubmit(
                asSupport.slack(),
                "summary_open",
                "summary_open",
                closeValues,
                () -> ticket.stubCloseFlow("ticket close"));

        // then: the closed card still shows the links
        closeStubs.awaitAllCalled(Duration.ofSeconds(5));
        ticket.applyChangesLocally().applyFormValues(closeValues).addLog("closed");

        var ticketResponse = supportBotClient.assertTicketExists(TicketByIdQuery.fromTicket(ticket));
        ticket.assertMatches(ticketResponse);
        assertThat(ticketResponse.issueLinks()).containsExactly(trackerIssue, githubIssue);

        // and: the issues list shows each issue with the ticket linked to it
        ImmutableList<SupportBotClient.LinkedIssueResponse> issues =
                supportBotClient.issueLinks(linkedFrom, LocalDate.now(ZoneOffset.UTC));
        assertThat(issues)
                .filteredOn(issue -> links.stream().anyMatch(link -> link.url().equals(issue.url())))
                .hasSize(2)
                .allSatisfy(issue -> assertThat(issue.tickets()).singleElement().satisfies(linked -> {
                    assertThat(linked.id()).isEqualTo(ticket.id());
                    assertThat(linked.status()).isEqualTo("closed");
                    assertThat(linked.team()).isEqualTo("connected-app");
                    assertThat(linked.linkedAt()).isNotNull();
                }));
        assertThat(issues)
                .filteredOn(issue -> issue.url().equals(githubIssue.url()))
                .singleElement()
                .satisfies(issue -> assertThat(issue.label()).isEqualTo(githubIssue.label()));
    }
}
