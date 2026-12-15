package com.coreeng.supportbot.docanalysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.coreeng.supportbot.config.SlackChannelRegistry;
import com.coreeng.supportbot.config.SlackTicketsProps;
import com.coreeng.supportbot.docanalysis.DocAnalysisReport.RunStatus;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunState.StopReason;
import com.coreeng.supportbot.ticket.TicketId;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The report over a real run service, so that what a request starts and what it shows agree. */
class DocAnalysisReportServiceTest {

    private static final LocalDate FROM = LocalDate.of(2026, 11, 2);
    private static final LocalDate TO = LocalDate.of(2026, 11, 15);
    private static final String CHANNEL = "C123";
    private static final String PROMPT_ID = "prompt-1";
    private static final Instant NOW = Instant.parse("2026-11-20T10:00:00Z");
    private static final Instant RETRY_AT = NOW.plus(Duration.ofMinutes(15));

    private final DocAnalysisRepository repository = mock(DocAnalysisRepository.class);
    private final DocClassifier classifier = mock(DocClassifier.class);
    private final DocAnalysisRunServiceTest.MutableClock clock = new DocAnalysisRunServiceTest.MutableClock(NOW);
    private List<TicketToClassify> due = List.of();
    private DocAnalysisReportService reports;

    @BeforeEach
    void setUp() {
        when(classifier.currentPromptId()).thenReturn(PROMPT_ID);
        when(repository.findDue(any(), any(), any(), any(), any(), anyInt())).thenAnswer(invocation -> due);
        // The due tickets are the window's, none of them classified yet.
        when(repository.findWindow(any(), any(), any())).thenAnswer(invocation -> due.stream()
                .map(ticket -> new WindowTicket(ticket.ticketId(), ticket.channelId(), ticket.threadTs(), NOW, null))
                .toList());
        when(classifier.classify(any(), any())).thenAnswer(invocation -> {
            TicketToClassify ticket = invocation.getArgument(1);
            return new ClassificationOutcome.ThreadFetchFailed(ticket.ticketId(), PROMPT_ID);
        });
        StubDocumentationSource source = new StubDocumentationSource();
        SlackChannelRegistry channels = new SlackChannelRegistry(
                new SlackTicketsProps(CHANNEL, List.of(), "eyes", "ticket", "white_check_mark", "rocket"));
        DocAnalysisRunService runService = new DocAnalysisRunService(
                new InMemoryAsyncJobRepository(),
                repository,
                classifier,
                source,
                channels,
                DocAnalysisRunServiceTest.props(),
                DocAnalysisRunServiceTest.llmProps(),
                Runnable::run,
                clock,
                new DocAnalysisUsage(new SimpleMeterRegistry()),
                duration -> {});
        reports = new DocAnalysisReportService(runService, classifier, repository, source, channels);
    }

    @Test
    void showsTheSlackOutageAndStartsNoSecondRunWhenARunEndedWithThreadsSlackDidNotReturn() {
        due = tickets(1, 2);
        RunStatus stopped = new RunStatus.Stopped(new StopReason.SlackOutage(RETRY_AT));

        assertThat(reports.report(FROM, TO).run()).isEqualTo(stopped);
        clock.set(NOW.plusSeconds(3));
        assertThat(reports.report(FROM, TO).run()).isEqualTo(stopped);

        verify(classifier, times(2)).classify(any(), any());
    }

    @Test
    void startsARunAgainOnceTheRetryTimeHasPassed() {
        due = tickets(1, 2);
        reports.report(FROM, TO);

        clock.set(RETRY_AT);
        reports.report(FROM, TO);

        verify(classifier, times(4)).classify(any(), any());
    }

    @Test
    void isIdleForAWindowWithNothingDueWhileNewRunsAreHeldOff() {
        due = tickets(1, 2);
        reports.report(FROM, TO);

        due = List.of();

        assertThat(reports.report(FROM.minusDays(30), TO.minusDays(30)).run()).isEqualTo(new RunStatus.Idle());
    }

    private static List<TicketToClassify> tickets(int... ids) {
        return IntStream.of(ids)
                .mapToObj(id -> new TicketToClassify(new TicketId(id), CHANNEL, "1700000000.00000" + id))
                .toList();
    }
}
