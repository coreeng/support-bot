package com.coreeng.supportbot.docanalysis;

import static com.coreeng.supportbot.docanalysis.ContextAnswer.Failed.PROVIDER_ERROR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import com.coreeng.supportbot.config.LlmProps;
import com.coreeng.supportbot.config.LlmProvider;
import com.coreeng.supportbot.config.SlackChannelRegistry;
import com.coreeng.supportbot.config.SlackTicketsProps;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunService.StartResult;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunState.Progress;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunState.StopReason;
import com.coreeng.supportbot.ticket.TicketId;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.util.unit.DataSize;

class DocAnalysisRunServiceTest {

    private static final LocalDate FROM = LocalDate.of(2026, 11, 2);
    private static final LocalDate TO = LocalDate.of(2026, 11, 15);
    private static final String CHANNEL = "C123";
    private static final String PROMPT_ID = "prompt-1";
    private static final Instant NOW = Instant.parse("2026-11-20T10:00:00Z");
    private static final Duration REQUEST_DELAY = Duration.ofMillis(500);
    private static final Duration FAILURE_RETRY_DELAY = Duration.ofHours(24);
    private static final Duration RUN_RETRY_DELAY = Duration.ofMinutes(15);
    private static final int MAX_ATTEMPTS = 3;
    private static final int MAX_TICKETS_PER_DAY = 500;
    private static final List<String> PROVIDER_FAILURE_REASONS =
            List.of(PROVIDER_ERROR, DocClassifier.PROVIDER_REJECTED);

    private final InMemoryAsyncJobRepository asyncJobs = new InMemoryAsyncJobRepository();
    private final DocAnalysisRepository repository = mock(DocAnalysisRepository.class);
    private final DocClassifier classifier = mock(DocClassifier.class);
    private final MutableClock clock = new MutableClock(NOW);
    private final List<Duration> waits = new ArrayList<>();
    private final Map<TicketId, List<ClassificationOutcome>> outcomes = new HashMap<>();
    private final List<TicketId> classified = new ArrayList<>();
    private StubDocumentationSource source = new StubDocumentationSource();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final DocAnalysisUsage usage = new DocAnalysisUsage(meterRegistry);
    private final Logger usageLogger = (Logger) LoggerFactory.getLogger(DocAnalysisUsage.class);
    private final ListAppender<ILoggingEvent> usageLogged = new ListAppender<>();
    private List<TicketToClassify> due = List.of();

    @BeforeEach
    void setUp() {
        when(classifier.currentPromptId()).thenReturn(PROMPT_ID);
        when(repository.findDue(eq(FROM), eq(TO), eq(List.of(CHANNEL)), eq(PROMPT_ID), any(), eq(MAX_ATTEMPTS)))
                .thenAnswer(invocation -> due);
        when(classifier.classify(any(), any())).thenAnswer(invocation -> {
            TicketToClassify ticket = invocation.getArgument(1);
            classified.add(ticket.ticketId());
            List<ClassificationOutcome> queued = outcomes.get(ticket.ticketId());
            return queued == null || queued.isEmpty() ? result(ticket.ticketId()) : queued.removeFirst();
        });
    }

    @BeforeEach
    void captureUsageLogs() {
        usageLogged.start();
        usageLogger.addAppender(usageLogged);
    }

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    @AfterEach
    void releaseUsageLogs() {
        usageLogger.detachAppender(usageLogged);
    }

    @Test
    void countsEveryCallOfARetriedTicketAndLogsItsTotalsOnceWithTheSourcesCalls() {
        due = tickets(1);
        source.mode("routed");
        List<ClassificationOutcome> queued = new ArrayList<>(List.of(providerFailed(1), result(id(1))));
        doAnswer(invocation -> {
                    usage.recordRoutingCall("routed", DocAnalysisUsageTest.response(300, 20));
                    usage.recordClassificationCall(
                            "routed", 2, 900, queued.size() == 2 ? null : DocAnalysisUsageTest.response(1_000, 50));
                    return queued.removeFirst();
                })
                .when(classifier)
                .classify(any(), any());

        service().start(FROM, TO);

        assertThat(counted(DocAnalysisUsage.MODEL_CALLS, "mode", "routed", "call", "routing"))
                .isEqualTo(2);
        assertThat(counted(DocAnalysisUsage.MODEL_CALLS, "mode", "routed", "call", "classification"))
                .isEqualTo(2);
        assertThat(counted(DocAnalysisUsage.TICKETS, "mode", "routed", "outcome", "missing"))
                .isEqualTo(1);
        assertThat(meterRegistry.find(DocAnalysisUsage.TICKETS).counters()).hasSize(1);
        assertThat(usageLogged.list)
                .extracting(ILoggingEvent::getFormattedMessage)
                .containsExactly(
                        "Documentation analysis of ticket 1 ended: mode=routed outcome=missing"
                                + " pages_sent=2 estimated_tokens=900 model_calls=4 input_tokens=1600 output_tokens=90 thinking_tokens=0");
    }

    @Test
    void startsEachTicketsTotalsAfreshAndCountsOneWhoseThreadSlackDidNotReturn() {
        due = tickets(1, 2);
        doAnswer(invocation -> {
                    TicketToClassify ticket = invocation.getArgument(1);
                    if (!ticket.ticketId().equals(id(1))) {
                        return threadFetchFailed(2);
                    }
                    usage.recordClassificationCall("stub", 2, 900, DocAnalysisUsageTest.response(1_000, 50));
                    return result(id(1));
                })
                .when(classifier)
                .classify(any(), any());

        service().start(FROM, TO);

        assertThat(counted(DocAnalysisUsage.TICKETS, "mode", "stub", "outcome", "thread_fetch_failed"))
                .isEqualTo(1);
        assertThat(usageLogged.list)
                .extracting(ILoggingEvent::getFormattedMessage)
                .containsExactly(
                        "Documentation analysis of ticket 1 ended: mode=stub outcome=missing"
                                + " pages_sent=2 estimated_tokens=900 model_calls=1 input_tokens=1000 output_tokens=50 thinking_tokens=0",
                        "Documentation analysis of ticket 2 ended: mode=stub outcome=thread_fetch_failed"
                                + " pages_sent=0 estimated_tokens=0 model_calls=0 input_tokens=0 output_tokens=0 thinking_tokens=0");
    }

    @Test
    void logsWhatATicketSpentWhenItsAnalysisThrowsWithoutCountingTheTicket() {
        due = tickets(1, 2);
        doAnswer(invocation -> {
                    usage.recordClassificationCall("stub", 2, 900, DocAnalysisUsageTest.response(1_000, 50));
                    throw new IllegalStateException("database down");
                })
                .when(classifier)
                .classify(any(), any());
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        assertThat(service.state().stopped()).isInstanceOf(StopReason.Failed.class);
        assertThat(counted(DocAnalysisUsage.MODEL_CALLS, "mode", "stub", "call", "classification"))
                .isEqualTo(1);
        assertThat(meterRegistry.find(DocAnalysisUsage.TICKETS).counters()).isEmpty();
        assertThat(usageLogged.list)
                .extracting(ILoggingEvent::getFormattedMessage)
                .containsExactly(
                        "Documentation analysis of ticket 1 ended: mode=stub outcome=cut_short"
                                + " pages_sent=2 estimated_tokens=900 model_calls=1 input_tokens=1000 output_tokens=50 thinking_tokens=0");
    }

    @Test
    void countsATicketTheProviderFailedOnEveryTryOnceAsAProviderError() {
        due = tickets(1, 2);
        alwaysProviderFailed(1);

        service().start(FROM, TO);

        assertThat(counted(DocAnalysisUsage.TICKETS, "mode", "stub", "outcome", "provider_error"))
                .isEqualTo(1);
        assertThat(counted(DocAnalysisUsage.TICKETS, "mode", "stub", "outcome", "missing"))
                .isEqualTo(1);
        assertThat(usageLogged.list).hasSize(2);
    }

    @Test
    void classifiesTheWindowsDueTicketsInTurnWithTheRequestDelayBetween() {
        due = tickets(1, 2, 3);

        assertThat(service().start(FROM, TO)).isEqualTo(StartResult.STARTED);

        verify(repository, times(2))
                .findDue(FROM, TO, List.of(CHANNEL), PROMPT_ID, NOW.minus(FAILURE_RETRY_DELAY), MAX_ATTEMPTS);
        assertThat(classified).containsExactly(id(1), id(2), id(3));
        assertThat(waits).containsExactly(REQUEST_DELAY, REQUEST_DELAY);
        assertThat(service().state()).isEqualTo(DocAnalysisRunState.IDLE);
        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNull();
    }

    @Test
    void reportsProgressWhileARunIsActiveAndStartsNoSecond() {
        due = tickets(1, 2);
        List<Runnable> dispatched = new ArrayList<>();
        DocAnalysisRunService service = service(dispatched::add);

        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.STARTED);
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.ALREADY_ACTIVE);

        assertThat(dispatched).hasSize(1);
        assertThat(service.state().active()).isEqualTo(new Progress(FROM, TO, 0, 0));

        dispatched.getFirst().run();

        assertThat(service.state().running()).isFalse();
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.STARTED);
    }

    @Test
    void startsNoRunWhenNoTicketIsDue() {
        assertThat(service().start(FROM, TO)).isEqualTo(StartResult.NOTHING_DUE);

        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNull();
        verify(classifier, never()).classify(any(), any());
    }

    @Test
    void failsWithoutClassifyingAnythingWhenTheSourceIsUnavailable() {
        source = StubDocumentationSource.unavailable("The documentation repository could not be read.");
        due = tickets(1);
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        verify(classifier, never()).classify(any(), any());
        Instant retryAt = NOW.plus(RUN_RETRY_DELAY);
        assertThat(service.state().stopped())
                .isEqualTo(
                        new StopReason.SourceUnavailable("The documentation repository could not be read.", retryAt));
        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNull();

        clock.set(NOW.plus(Duration.ofMinutes(1)));
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.HELD_OFF);

        clock.set(retryAt);
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.STARTED);
    }

    @Test
    void showsHowManyTicketsAreDueBeforeTheFirstIsDone() {
        due = tickets(1, 2);
        AtomicReference<DocAnalysisRunService> running = new AtomicReference<>();
        List<Progress> seen = new ArrayList<>();
        doAnswer(invocation -> {
                    seen.add(running.get().state().active());
                    return result(id(1));
                })
                .when(classifier)
                .classify(any(), any());
        running.set(service());

        running.get().start(FROM, TO);

        assertThat(seen).containsExactly(new Progress(FROM, TO, 0, 2), new Progress(FROM, TO, 1, 2));
    }

    @Test
    void startsNothingAndKeepsNoJobWhenTheExecutorRefusesTheRun() {
        due = tickets(1);
        DocAnalysisRunService service = service(task -> {
            throw new RejectedExecutionException("shutting down");
        });

        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.ALREADY_ACTIVE);

        assertThat(service.state()).isEqualTo(DocAnalysisRunState.IDLE);
        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNull();
    }

    @Test
    void carriesOnPastATicketThatFailsToClassify() {
        due = tickets(1, 2);
        outcomes(1, attemptFailed(1, false));
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        assertThat(classified).containsExactly(id(1), id(2));
        assertThat(service.state()).isEqualTo(DocAnalysisRunState.IDLE);
        verify(classifier, never()).recordFailedAttempt(any(), anyString(), anyString());
    }

    @Test
    void retriesAProviderFailureWithLongerWaitsAndRecordsNothingWhenARetryPasses() {
        due = tickets(1);
        outcomes(1, providerFailed(1), providerFailed(1));

        service().start(FROM, TO);

        assertThat(classified).containsExactly(id(1), id(1), id(1));
        assertThat(waits).containsExactly(Duration.ofSeconds(5), Duration.ofSeconds(20));
        verify(classifier, never()).recordFailedAttempt(any(), anyString(), anyString());
    }

    @Test
    void tellsTheSessionEachTicketIsDoneOnlyOnceItsRetriesAreOver() {
        due = tickets(1, 2);
        outcomes(1, providerFailed(1), providerFailed(1));
        List<Integer> doneAtEachCall = new ArrayList<>();
        doAnswer(invocation -> {
                    doneAtEachCall.add(source.ticketsDone());
                    TicketToClassify ticket = invocation.getArgument(1);
                    List<ClassificationOutcome> queued = outcomes.get(ticket.ticketId());
                    return queued == null || queued.isEmpty() ? result(ticket.ticketId()) : queued.removeFirst();
                })
                .when(classifier)
                .classify(any(), any());

        service().start(FROM, TO);

        // Ticket 1's first call and its two retries, then ticket 2's call.
        assertThat(doneAtEachCall).containsExactly(0, 0, 0, 1);
        assertThat(source.ticketsDone()).isEqualTo(2);
    }

    @Test
    void recordsAProviderErrorAfterThreeRetriesAndCarriesOn() {
        due = tickets(1, 2);
        outcomes(1, providerFailed(1), providerFailed(1), providerFailed(1), providerFailed(1));
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        assertThat(classified).containsExactly(id(1), id(1), id(1), id(1), id(2));
        verify(classifier).recordFailedAttempt(id(1), PROMPT_ID, PROVIDER_ERROR);
        assertThat(service.state()).isEqualTo(DocAnalysisRunState.IDLE);
    }

    @Test
    void stopsAfterFiveProviderErrorsInARowKeepsThemGivesBackTheirAttemptsAndHoldsOffNewRuns() {
        due = tickets(1, 2, 3, 4, 5, 6);
        IntStream.rangeClosed(1, 6).forEach(this::alwaysProviderFailed);
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        assertThat(classified).doesNotContain(id(6));
        IntStream.rangeClosed(1, 5)
                .forEach(ticket -> verify(classifier).recordFailedAttempt(id(ticket), PROMPT_ID, PROVIDER_ERROR));
        verify(repository).giveBackAttempts(List.of(id(1), id(2), id(3), id(4), id(5)), PROVIDER_FAILURE_REASONS);
        Instant retryAt = NOW.plus(RUN_RETRY_DELAY);
        assertThat(service.state().stopped()).isEqualTo(new StopReason.ProviderOutage(retryAt));
        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNull();

        clock.set(NOW.plus(Duration.ofMinutes(1)));
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.HELD_OFF);

        clock.set(retryAt);
        outcomes.clear();
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.STARTED);
    }

    @Test
    void aTicketThatClassifiesBreaksTheProviderErrorStreak() {
        due = tickets(1, 2, 3, 4, 5, 6, 7, 8, 9);
        IntStream.of(1, 2, 3, 4, 6, 7, 8, 9).forEach(this::alwaysProviderFailed);
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        verify(repository, never()).giveBackAttempts(any(), any());
        assertThat(service.state()).isEqualTo(DocAnalysisRunState.IDLE);
    }

    @Test
    void stopsAfterFiveProviderRejectionsInARowAsTheProviderRejectingAndGivesBackTheirAttempts() {
        due = tickets(1, 2, 3, 4, 5, 6);
        IntStream.rangeClosed(1, 6).forEach(ticket -> outcomes(ticket, providerRejected(ticket)));
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        assertThat(classified).containsExactly(id(1), id(2), id(3), id(4), id(5));
        assertThat(waits).doesNotContainAnyElementsOf(DocAnalysisRunService.PROVIDER_RETRY_WAITS);
        verify(classifier, never()).recordFailedAttempt(any(), anyString(), anyString());
        verify(repository).giveBackAttempts(List.of(id(1), id(2), id(3), id(4), id(5)), PROVIDER_FAILURE_REASONS);
        Instant retryAt = NOW.plus(RUN_RETRY_DELAY);
        assertThat(service.state().stopped()).isEqualTo(new StopReason.ProviderRejecting(retryAt));

        clock.set(NOW.plus(Duration.ofMinutes(1)));
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.HELD_OFF);
    }

    @Test
    void stopsAsAnOutageWhenTheStreakMixesProviderErrorsAndRejections() {
        due = tickets(1, 2, 3, 4, 5);
        IntStream.of(1, 3).forEach(ticket -> outcomes(ticket, providerRejected(ticket)));
        IntStream.of(2, 4, 5).forEach(this::alwaysProviderFailed);
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        verify(repository).giveBackAttempts(List.of(id(1), id(2), id(3), id(4), id(5)), PROVIDER_FAILURE_REASONS);
        assertThat(service.state().stopped()).isEqualTo(new StopReason.ProviderOutage(NOW.plus(RUN_RETRY_DELAY)));
    }

    @Test
    void aTicketThatClassifiesBreaksTheProviderRejectionStreak() {
        due = tickets(1, 2, 3, 4, 5, 6, 7, 8, 9);
        IntStream.of(1, 2, 3, 4, 6, 7, 8, 9).forEach(ticket -> outcomes(ticket, providerRejected(ticket)));
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        verify(repository, never()).giveBackAttempts(any(), any());
        assertThat(service.state()).isEqualTo(DocAnalysisRunState.IDLE);
    }

    @Test
    void stillStopsForTheProviderWhenTheAttemptsCannotBeGivenBack() {
        due = tickets(1, 2, 3, 4, 5);
        IntStream.rangeClosed(1, 5).forEach(ticket -> outcomes(ticket, providerRejected(ticket)));
        doThrow(new IllegalStateException("database down")).when(repository).giveBackAttempts(any(), any());
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        assertThat(service.state().stopped()).isEqualTo(new StopReason.ProviderRejecting(NOW.plus(RUN_RETRY_DELAY)));
        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNull();
    }

    @Test
    void retriesNoMoreThanTheRunsRetryBudget() {
        due = tickets(1, 2, 3, 4, 5);
        IntStream.rangeClosed(1, 4).forEach(this::alwaysProviderFailed);
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        // 3 retries each for tickets 1 to 3, then the last of the 10 for ticket 4.
        assertThat(classified.stream().filter(id(4)::equals)).hasSize(2);
        assertThat(classified).hasSize(4 + DocAnalysisRunService.MAX_RETRIES_PER_RUN + 1);
        assertThat(waits.stream().filter(DocAnalysisRunService.PROVIDER_RETRY_WAITS::contains))
                .hasSize(DocAnalysisRunService.MAX_RETRIES_PER_RUN);
        IntStream.rangeClosed(1, 4)
                .forEach(ticket -> verify(classifier).recordFailedAttempt(id(ticket), PROMPT_ID, PROVIDER_ERROR));
        assertThat(service.state()).isEqualTo(DocAnalysisRunState.IDLE);
    }

    @Test
    void stopsAfterThreeThreadsInARowCannotBeFetchedRecordsNothingAndHoldsOffNewRuns() {
        due = tickets(1, 2, 3, 4);
        IntStream.rangeClosed(1, 4).forEach(ticket -> outcomes(ticket, threadFetchFailed(ticket)));
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        assertThat(classified).containsExactly(id(1), id(2), id(3));
        verify(classifier, never()).recordFailedAttempt(any(), anyString(), anyString());
        Instant retryAt = NOW.plus(RUN_RETRY_DELAY);
        assertThat(service.state().stopped()).isEqualTo(new StopReason.SlackOutage(retryAt));
        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNull();

        clock.set(NOW.plus(Duration.ofMinutes(1)));
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.HELD_OFF);

        clock.set(retryAt);
        outcomes.clear();
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.STARTED);
    }

    @Test
    void aTicketWhoseThreadIsFetchedBreaksTheThreadFetchStreakWhateverComesOfIt() {
        due = tickets(1, 2, 3, 4, 5, 6, 7, 8);
        IntStream.of(1, 2, 4, 5, 7, 8).forEach(ticket -> outcomes(ticket, threadFetchFailed(ticket)));
        alwaysProviderFailed(3);
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        assertThat(classified).contains(id(8));
    }

    @Test
    void holdsOffNewRunsWhenARunEndsWithThreadsSlackDidNotReturn() {
        due = tickets(1, 2, 3);
        outcomes(1, threadFetchFailed(1));
        outcomes(3, threadFetchFailed(3));
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        assertThat(classified).containsExactly(id(1), id(2), id(3));
        Instant retryAt = NOW.plus(RUN_RETRY_DELAY);
        assertThat(service.state().stopped()).isEqualTo(new StopReason.SlackOutage(retryAt));
        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNull();

        clock.set(NOW.plus(Duration.ofMinutes(1)));
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.HELD_OFF);
        assertThat(classified).hasSize(3);
    }

    @Test
    void looksForNoDueTicketsWhileNewRunsAreHeldOff() {
        due = tickets(1, 2, 3);
        IntStream.rangeClosed(1, 3).forEach(ticket -> outcomes(ticket, threadFetchFailed(ticket)));
        DocAnalysisRunService service = service();
        service.start(FROM, TO);
        clearInvocations(repository);

        due = List.of();

        // The page polls while a stop holds runs off, so the hold-off is checked first.
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.HELD_OFF);
        verify(repository, never()).findDue(any(), any(), any(), any(), any(), anyInt());
    }

    @Test
    void stopsAtTheDailyLimitAndStartsNoRunWhileItIsReached() {
        due = tickets(1, 2, 3);
        when(repository.countAttemptedSince(NOW.minus(Duration.ofHours(24)))).thenReturn(MAX_TICKETS_PER_DAY - 1);
        DocAnalysisRunService service = service();

        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.STARTED);

        assertThat(classified).containsExactly(id(1));
        assertThat(service.state().stopped()).isEqualTo(new StopReason.DailyLimitReached());

        when(repository.countAttemptedSince(NOW.minus(Duration.ofHours(24)))).thenReturn(MAX_TICKETS_PER_DAY);
        clearInvocations(repository);
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.DAILY_LIMIT_REACHED);
        assertThat(classified).containsExactly(id(1));
        assertThat(service.state().stopped()).isEqualTo(new StopReason.DailyLimitReached());
        verify(repository, never()).findDue(any(), any(), any(), any(), any(), anyInt());
    }

    @Test
    void resumesOnStartupTheRunARestartInterrupted() {
        due = tickets(1, 2);
        service(task -> {}).start(FROM, TO);
        assertThat(classified).isEmpty();

        DocAnalysisRunService afterRestart = service();
        afterRestart.resumeOnStartup();

        assertThat(classified).containsExactly(id(1), id(2));
        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNull();
    }

    @Test
    void deletesAJobItCannotReadOnStartup() {
        asyncJobs.tryStartJob(DocAnalysisRunService.JOB_ID, "not a window");

        service().resumeOnStartup();

        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNull();
        verify(classifier, never()).classify(any(), any());
    }

    @Test
    void keepsTheJobForTheNextStartupWhenInterruptedAndRecordsNoProviderError() {
        due = tickets(1, 2);
        doAnswer(invocation -> {
                    Thread.currentThread().interrupt();
                    return providerFailed(1);
                })
                .when(classifier)
                .classify(any(), any());
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNotNull();
        verify(classifier, never()).recordFailedAttempt(any(), anyString(), anyString());
        assertThat(service.state().running()).isFalse();
    }

    @Test
    void keepsTheJobWhenInterruptedAfterTheLastRetryAndRecordsNoProviderError() {
        due = tickets(1);
        AtomicInteger calls = new AtomicInteger();
        DocAnalysisRunService service = service();
        doAnswer(invocation -> {
                    if (calls.incrementAndGet() > DocAnalysisRunService.PROVIDER_RETRY_WAITS.size()) {
                        Thread.currentThread().interrupt();
                    }
                    return providerFailed(1);
                })
                .when(classifier)
                .classify(any(), any());

        service.start(FROM, TO);

        assertThat(waits).isEqualTo(DocAnalysisRunService.PROVIDER_RETRY_WAITS);
        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNotNull();
        verify(classifier, never()).recordFailedAttempt(any(), anyString(), anyString());
    }

    @Test
    void keepsTheJobWhenACallThrowsBecauseTheRunWasInterrupted() {
        due = tickets(1, 2);
        doAnswer(invocation -> {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("the call was interrupted");
                })
                .when(classifier)
                .classify(any(), any());
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNotNull();
        assertThat(service.state()).isEqualTo(DocAnalysisRunState.IDLE);
    }

    @Test
    void keepsTheJobWhenInterruptedEvenIfTheRunStoppedForAnotherReason() {
        source = StubDocumentationSource.unavailable("The documentation repository could not be read.");
        due = tickets(1);
        DocAnalysisRunService service = service(task -> {
            Thread.currentThread().interrupt();
            task.run();
        });

        service.start(FROM, TO);

        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNotNull();
    }

    @Test
    void aShutdownInterruptsTheRunAndKeepsTheJobForTheNextStartup() throws InterruptedException {
        due = tickets(1, 2);
        CountDownLatch classifying = new CountDownLatch(1);
        CountDownLatch never = new CountDownLatch(1);
        doAnswer(invocation -> {
                    classifying.countDown();
                    try {
                        never.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    throw new IllegalStateException("the call was interrupted");
                })
                .when(classifier)
                .classify(any(), any());
        List<Thread> workers = new ArrayList<>();
        DocAnalysisRunService service = service(task -> {
            Thread worker = new Thread(task);
            workers.add(worker);
            worker.start();
        });

        service.start(FROM, TO);
        assertThat(classifying.await(5, TimeUnit.SECONDS)).isTrue();
        service.stopOnShutdown();
        workers.getFirst().join(5_000);

        assertThat(workers.getFirst().isAlive()).isFalse();
        assertThat(service.state().running()).isFalse();
        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNotNull();
        verify(classifier, times(1)).classify(any(), any());
    }

    @Test
    void failsTheRunWhenThePromptCannotBeLoadedAndHoldsOffNewRuns() {
        due = tickets(1, 2);
        doThrow(new AnalysisPromptLoadException("no prompt")).when(classifier).classify(any(), any());
        DocAnalysisRunService service = service();

        service.start(FROM, TO);

        Instant retryAt = NOW.plus(RUN_RETRY_DELAY);
        assertThat(service.state().stopped()).isEqualTo(new StopReason.Failed(retryAt));
        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNull();
        verify(classifier, times(1)).classify(any(), any());

        clock.set(NOW.plus(Duration.ofMinutes(1)));
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.HELD_OFF);
        verify(classifier, times(1)).classify(any(), any());

        clock.set(retryAt);
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.STARTED);
    }

    @Test
    void triesAgainWhenTheJobCannotBeDeletedAtTheEndOfARun() {
        due = tickets(1);
        asyncJobs.failNextDeletes(2);

        service().start(FROM, TO);

        assertThat(waits).isEqualTo(DocAnalysisRunService.JOB_RELEASE_WAITS);
        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNull();
    }

    @Test
    void endsTheRunWhenTheJobCannotBeDeletedAfterEveryTry() {
        due = tickets(1);
        asyncJobs.failNextDeletes(3);
        DocAnalysisRunService service = service();

        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.STARTED);

        assertThat(service.state()).isEqualTo(DocAnalysisRunState.IDLE);
        assertThat(asyncJobs.findJob(DocAnalysisRunService.JOB_ID)).isNotNull();
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.ALREADY_ACTIVE);
    }

    private DocAnalysisRunService service() {
        return service(Runnable::run);
    }

    private DocAnalysisRunService service(Executor executor) {
        return new DocAnalysisRunService(
                asyncJobs,
                repository,
                classifier,
                source,
                new SlackChannelRegistry(
                        new SlackTicketsProps(CHANNEL, List.of(), "eyes", "ticket", "white_check_mark", "rocket")),
                props(),
                llmProps(),
                executor,
                clock,
                usage,
                duration -> {
                    if (Thread.interrupted()) {
                        throw new InterruptedException();
                    }
                    waits.add(duration);
                });
    }

    private double counted(String name, String... tags) {
        Counter counter = meterRegistry.find(name).tags(tags).counter();
        return counter == null ? 0 : counter.count();
    }

    private void outcomes(int ticket, ClassificationOutcome... queued) {
        outcomes.put(id(ticket), new ArrayList<>(List.of(queued)));
    }

    private void alwaysProviderFailed(int ticket) {
        outcomes(
                ticket, providerFailed(ticket), providerFailed(ticket), providerFailed(ticket), providerFailed(ticket));
    }

    private static TicketId id(int ticket) {
        return new TicketId(ticket);
    }

    private static List<TicketToClassify> tickets(int... ids) {
        return IntStream.of(ids)
                .mapToObj(id -> new TicketToClassify(id(id), CHANNEL, "1700000000.00000" + id))
                .toList();
    }

    private static ClassificationOutcome result(TicketId ticketId) {
        return new ClassificationOutcome.Classified(new DocAnalysis.Result(
                ticketId,
                PROMPT_ID,
                DocClassification.MISSING,
                "github",
                "v1",
                "How do I rotate a deploy key?",
                null,
                List.of(),
                List.of(),
                List.of(),
                null,
                null,
                null,
                "No page covers it.",
                "test-model",
                NOW));
    }

    private static ClassificationOutcome attemptFailed(int ticket, boolean retryable) {
        return new ClassificationOutcome.AttemptFailed(
                new DocAnalysis.FailedAttempt(id(ticket), PROMPT_ID, NOW, "quote_not_found", 1, retryable));
    }

    private static ClassificationOutcome threadFetchFailed(int ticket) {
        return new ClassificationOutcome.ThreadFetchFailed(id(ticket), PROMPT_ID);
    }

    private static ClassificationOutcome providerRejected(int ticket) {
        return new ClassificationOutcome.AttemptFailed(
                new DocAnalysis.FailedAttempt(id(ticket), PROMPT_ID, NOW, DocClassifier.PROVIDER_REJECTED, 1, true));
    }

    private static ClassificationOutcome providerFailed(int ticket) {
        return new ClassificationOutcome.ProviderFailed(id(ticket), PROMPT_ID);
    }

    static DocumentationAnalysisProps props() {
        return props(MAX_TICKETS_PER_DAY);
    }

    static DocumentationAnalysisProps props(int maxTicketsPerDay) {
        return new DocumentationAnalysisProps(
                false,
                10_000,
                maxTicketsPerDay,
                5,
                FAILURE_RETRY_DELAY,
                MAX_ATTEMPTS,
                RUN_RETRY_DELAY,
                Duration.ofMinutes(5),
                "whole",
                new DocumentationAnalysisProps.Source(
                        "github",
                        new DocumentationAnalysisProps.GitHub(
                                "",
                                "main",
                                "docs",
                                List.of(".md"),
                                "/tmp/documentation-analysis",
                                Duration.ofHours(24),
                                DataSize.ofMegabytes(50),
                                5000)));
    }

    static LlmProps llmProps() {
        return new LlmProps(
                LlmProvider.NONE,
                "configured-model",
                REQUEST_DELAY,
                new LlmProps.Vertex("", ""),
                new LlmProps.Proxy("", new LlmProps.Proxy.Auth(""), Duration.ofSeconds(30)),
                new LlmProps.Anthropic("", "", Duration.ofSeconds(60), 16000),
                new LlmProps.Stub(false));
    }

    static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void set(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
