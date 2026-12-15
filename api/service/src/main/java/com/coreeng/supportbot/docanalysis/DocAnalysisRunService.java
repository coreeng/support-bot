package com.coreeng.supportbot.docanalysis;

import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.asyncjob.AsyncJobRepository;
import com.coreeng.supportbot.config.ConditionalOnLlmEnabled;
import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import com.coreeng.supportbot.config.LlmProps;
import com.coreeng.supportbot.config.SlackChannelRegistry;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunState.Progress;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunState.StopReason;
import com.coreeng.supportbot.ticket.TicketId;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Classifies a window's due tickets in the background, one at a time.
 *
 * <p>The run holds an {@code async_job} row of its own and runs on its own single-thread executor, so
 * it never waits for, or holds up, the analysis job and Support Summary refresh, which share theirs.
 */
@Service
@ConditionalOnLlmEnabled
@ConditionalOnProperty(name = "documentation-analysis.enabled", havingValue = "true")
@Slf4j
public class DocAnalysisRunService {

    static final String JOB_ID = "documentation-analysis";
    /** Tickets in a row the provider failed or rejected before the run stops. */
    static final int PROVIDER_FAILURE_STREAK = 5;

    static final int THREAD_FETCH_FAILURE_STREAK = 3;
    static final List<Duration> JOB_RELEASE_WAITS = List.of(Duration.ofSeconds(1), Duration.ofSeconds(5));
    static final List<Duration> PROVIDER_RETRY_WAITS =
            List.of(Duration.ofSeconds(5), Duration.ofSeconds(20), Duration.ofSeconds(60));
    /**
     * Retries one run makes in all, so a run makes at most this many classification calls more
     * than it has tickets. Past it, a provider failure is recorded without a retry.
     */
    static final int MAX_RETRIES_PER_RUN = 10;

    private static final List<String> PROVIDER_FAILURE_REASONS =
            List.of(ContextAnswer.Failed.PROVIDER_ERROR, DocClassifier.PROVIDER_REJECTED);

    private static final Duration DAY = Duration.ofHours(24);
    private static final ObjectMapper JOB_DATA = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES);

    private final AsyncJobRepository asyncJobRepository;
    private final DocAnalysisRepository repository;
    private final DocClassifier classifier;
    private final DocumentationSource source;
    private final SlackChannelRegistry channelRegistry;
    private final DocumentationAnalysisProps props;
    private final LlmProps llmProps;
    private final Executor executor;
    private final Clock clock;
    private final DocAnalysisUsage usage;
    private final Sleeper sleeper;

    private final AtomicReference<DocAnalysisRunState> state = new AtomicReference<>(DocAnalysisRunState.IDLE);
    private volatile @Nullable Thread worker;

    public enum StartResult {
        STARTED,
        ALREADY_ACTIVE,
        NOTHING_DUE,
        HELD_OFF,
        DAILY_LIMIT_REACHED
    }

    @Autowired
    public DocAnalysisRunService(
            AsyncJobRepository asyncJobRepository,
            DocAnalysisRepository repository,
            DocClassifier classifier,
            DocumentationSource source,
            SlackChannelRegistry channelRegistry,
            DocumentationAnalysisProps props,
            LlmProps llmProps,
            @Qualifier("docAnalysisTaskExecutor") Executor executor,
            Clock clock,
            DocAnalysisUsage usage) {
        this(
                asyncJobRepository,
                repository,
                classifier,
                source,
                channelRegistry,
                props,
                llmProps,
                executor,
                clock,
                usage,
                Sleeper.THREAD);
    }

    DocAnalysisRunService(
            AsyncJobRepository asyncJobRepository,
            DocAnalysisRepository repository,
            DocClassifier classifier,
            DocumentationSource source,
            SlackChannelRegistry channelRegistry,
            DocumentationAnalysisProps props,
            LlmProps llmProps,
            Executor executor,
            Clock clock,
            DocAnalysisUsage usage,
            Sleeper sleeper) {
        this.asyncJobRepository = asyncJobRepository;
        this.repository = repository;
        this.classifier = classifier;
        this.source = source;
        this.channelRegistry = channelRegistry;
        this.props = props;
        this.llmProps = llmProps;
        this.executor = executor;
        this.clock = clock;
        this.usage = usage;
        this.sleeper = sleeper;
    }

    /**
     * Starts a run over the window when none is active, one is allowed and a ticket is due, and
     * returns without waiting for it.
     *
     * <p>The hold-off and the daily limit are checked before the due tickets are looked for, so a
     * page polled while either holds runs no window query here. {@link StartResult#HELD_OFF} and
     * {@link StartResult#DAILY_LIMIT_REACHED} therefore say nothing of whether a ticket is due.
     *
     * @param from first day of the window, inclusive, in UTC
     * @param to last day of the window, inclusive, in UTC
     * @throws AnalysisPromptLoadException when no documentation classification prompt is in use
     */
    public StartResult start(LocalDate from, LocalDate to) {
        if (asyncJobRepository.findJob(JOB_ID) != null) {
            return StartResult.ALREADY_ACTIVE;
        }
        StopReason stopped = state.get().stopped();
        Instant retryAt = stopped == null ? null : stopped.retryAt();
        if (retryAt != null && clock.instant().isBefore(retryAt)) {
            return StartResult.HELD_OFF;
        }
        if (attemptsLeftToday() <= 0) {
            state.set(new DocAnalysisRunState(null, new StopReason.DailyLimitReached()));
            return StartResult.DAILY_LIMIT_REACHED;
        }
        if (due(from, to, classifier.currentPromptId()).isEmpty()) {
            return StartResult.NOTHING_DUE;
        }
        if (!asyncJobRepository.tryStartJob(JOB_ID, encode(new Window(from, to)))) {
            return StartResult.ALREADY_ACTIVE;
        }
        log.info("Started documentation analysis for {}..{}", from, to);
        return dispatch(from, to) ? StartResult.STARTED : StartResult.ALREADY_ACTIVE;
    }

    /** Never touches the documentation source. */
    public DocAnalysisRunState state() {
        return state.get();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void resumeOnStartup() {
        try {
            AsyncJobRepository.AsyncJob job = asyncJobRepository.findJob(JOB_ID);
            if (job == null) {
                return;
            }
            Window window = decode(job.data());
            if (window == null) {
                log.error("Corrupt documentation analysis job data '{}', deleting job", job.data());
                asyncJobRepository.deleteJob(JOB_ID);
                return;
            }
            log.info("Resuming documentation analysis for {}..{}", window.from(), window.to());
            dispatch(window.from(), window.to());
        } catch (RuntimeException e) {
            log.error("Failed to resume documentation analysis on startup", e);
        }
    }

    /**
     * Interrupts the run, so that a shutdown is not held up by model calls nobody will read. The
     * run leaves its row and the next startup resumes it.
     */
    @EventListener(ContextClosedEvent.class)
    public void stopOnShutdown() {
        Thread running = worker;
        if (running != null) {
            running.interrupt();
        }
    }

    private boolean dispatch(LocalDate from, LocalDate to) {
        state.set(new DocAnalysisRunState(new Progress(from, to, 0, 0), null));
        try {
            executor.execute(() -> run(from, to));
            return true;
        } catch (RejectedExecutionException e) {
            log.error("Executor rejected documentation analysis, cleaning up DB record", e);
            state.set(DocAnalysisRunState.IDLE);
            asyncJobRepository.deleteJob(JOB_ID);
            return false;
        }
    }

    private void run(LocalDate from, LocalDate to) {
        worker = Thread.currentThread();
        StopReason stopped = null;
        try {
            stopped = classifyWindow(from, to);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            if (!Thread.currentThread().isInterrupted()) {
                log.error("Documentation analysis for {}..{} failed", from, to, e);
                stopped = new StopReason.Failed(retryAt());
            }
        } finally {
            worker = null;
            state.set(new DocAnalysisRunState(null, stopped));
            // An interrupt is a shutdown, whatever the run came to: the row stays so the next startup
            // resumes the run.
            if (Thread.currentThread().isInterrupted()) {
                log.warn("Documentation analysis for {}..{} interrupted; it resumes on startup", from, to);
            } else {
                releaseJob();
            }
        }
    }

    /** A row left behind would refuse every start until the next startup, so the delete is retried. */
    private void releaseJob() {
        for (int attempt = 0; ; attempt++) {
            try {
                asyncJobRepository.deleteJob(JOB_ID);
                return;
            } catch (RuntimeException e) {
                if (attempt == JOB_RELEASE_WAITS.size()) {
                    log.error("Could not delete the documentation analysis job; no run starts until a restart", e);
                    return;
                }
                log.warn("Could not delete the documentation analysis job; trying again", e);
            }
            try {
                sleeper.sleep(JOB_RELEASE_WAITS.get(attempt));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private Instant retryAt() {
        return clock.instant().plus(props.runRetryDelay());
    }

    private @Nullable StopReason classifyWindow(LocalDate from, LocalDate to) throws InterruptedException {
        int allowed = attemptsLeftToday();
        if (allowed <= 0) {
            log.info("Documentation analysis for {}..{} not run: the daily limit is reached", from, to);
            return new StopReason.DailyLimitReached();
        }
        OpenResult opened = source.open();
        if (opened instanceof OpenResult.Unavailable unavailable) {
            log.warn("Documentation analysis for {}..{} not run: {}", from, to, unavailable.reason());
            return new StopReason.SourceUnavailable(unavailable.reason(), retryAt());
        }
        DocumentationSession session = ((OpenResult.Opened) opened).session();

        List<TicketToClassify> due = due(from, to, classifier.currentPromptId());
        log.info("Documentation analysis for {}..{}: {} ticket(s) due", from, to, due.size());
        state.set(new DocAnalysisRunState(new Progress(from, to, 0, due.size()), null));
        List<TicketId> providerFailures = new ArrayList<>();
        int providerRejections = 0;
        RetryBudget retries = new RetryBudget(MAX_RETRIES_PER_RUN);
        int threadFetchFailures = 0;
        boolean threadsLeftUnfetched = false;
        int done = 0;
        for (TicketToClassify ticket : due) {
            if (done >= allowed) {
                log.info("Documentation analysis stopped at the daily limit after {}/{}", done, due.size());
                return new StopReason.DailyLimitReached();
            }
            if (done > 0) {
                sleeper.sleep(llmProps.requestDelay());
            }
            usage.startTicket();
            ClassificationOutcome outcome;
            boolean ended = false;
            try {
                outcome = classifyRetrying(session, ticket, retries);
                ended = true;
            } finally {
                session.ticketDone();
                if (!ended) {
                    // Interrupted, or saving the result threw: log the calls already made.
                    usage.ticketCutShort(ticket.ticketId(), source.mode());
                }
            }
            usage.finishTicket(ticket.ticketId(), source.mode(), outcome);
            if (outcome instanceof ClassificationOutcome.ThreadFetchFailed) {
                threadFetchFailures++;
                threadsLeftUnfetched = true;
                if (threadFetchFailures == THREAD_FETCH_FAILURE_STREAK) {
                    Instant retryAt = retryAt();
                    log.warn(
                            "Documentation analysis stopped: Slack failed to return {} threads in a row; next run from {}",
                            THREAD_FETCH_FAILURE_STREAK,
                            retryAt);
                    return new StopReason.SlackOutage(retryAt);
                }
            } else if (outcome instanceof ClassificationOutcome.ProviderFailed || isProviderRejection(outcome)) {
                threadFetchFailures = 0;
                if (outcome instanceof ClassificationOutcome.ProviderFailed failed) {
                    classifier.recordFailedAttempt(
                            failed.ticketId(), failed.promptId(), ContextAnswer.Failed.PROVIDER_ERROR);
                } else {
                    providerRejections++;
                }
                providerFailures.add(ticket.ticketId());
                if (providerFailures.size() == PROVIDER_FAILURE_STREAK) {
                    return stopForTheProvider(providerFailures, providerRejections == providerFailures.size());
                }
            } else {
                threadFetchFailures = 0;
                providerFailures.clear();
                providerRejections = 0;
            }
            done++;
            state.set(new DocAnalysisRunState(new Progress(from, to, done, due.size()), null));
        }
        if (threadsLeftUnfetched) {
            // Nothing was recorded against those tickets, so they are still due: without a stop, the
            // next request would start the same run again.
            Instant retryAt = retryAt();
            log.warn(
                    "Documentation analysis for {}..{} ended with threads Slack did not return; next run from {}",
                    from,
                    to,
                    retryAt);
            return new StopReason.SlackOutage(retryAt);
        }
        log.info("Documentation analysis for {}..{} completed: {} ticket(s)", from, to, done);
        return null;
    }

    private static boolean isProviderRejection(ClassificationOutcome outcome) {
        return outcome instanceof ClassificationOutcome.AttemptFailed failed
                && failed.attempt().reasonCode().equals(DocClassifier.PROVIDER_REJECTED);
    }

    /**
     * Stops the run after {@link #PROVIDER_FAILURE_STREAK} tickets in a row failed or were rejected
     * on the provider. Their failed attempts are kept, so they count towards the daily limit and wait
     * {@code failure-retry-delay}, but each gives back the attempt it cost: the cause was the
     * provider's, not the ticket's. A failed attempt counts at least one, so a ticket on its first
     * keeps it.
     */
    private StopReason stopForTheProvider(List<TicketId> ticketIds, boolean allRejected) {
        try {
            repository.giveBackAttempts(ticketIds, PROVIDER_FAILURE_REASONS);
        } catch (RuntimeException e) {
            if (Thread.currentThread().isInterrupted()) {
                throw e;
            }
            log.error(
                    "Could not give back the attempts of tickets {} after the provider stopped the run", ticketIds, e);
        }
        Instant retryAt = retryAt();
        if (allRejected) {
            log.warn(
                    "Documentation analysis stopped: the provider rejected {} tickets in a row; check the model,"
                            + " any gateway in front of it and their settings; next run from {}",
                    ticketIds.size(),
                    retryAt);
            return new StopReason.ProviderRejecting(retryAt);
        }
        log.warn(
                "Documentation analysis stopped: the provider failed or rejected {} tickets in a row; next run from {}",
                ticketIds.size(),
                retryAt);
        return new StopReason.ProviderOutage(retryAt);
    }

    private ClassificationOutcome classifyRetrying(
            DocumentationSession session, TicketToClassify ticket, RetryBudget retries) throws InterruptedException {
        ClassificationOutcome outcome = classifier.classify(session, ticket);
        for (Duration wait : PROVIDER_RETRY_WAITS) {
            if (!(outcome instanceof ClassificationOutcome.ProviderFailed)) {
                return outcome;
            }
            if (!retries.take()) {
                log.info(
                        "The provider failed on ticket {}; not retried, as this run has made its {} retries",
                        ticket.ticketId(),
                        MAX_RETRIES_PER_RUN);
                break;
            }
            log.info("The provider failed on ticket {}; retrying in {}", ticket.ticketId(), wait);
            sleeper.sleep(wait);
            outcome = classifier.classify(session, ticket);
        }
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        return outcome;
    }

    /** The retries left to one run. */
    private static final class RetryBudget {
        private int left;

        RetryBudget(int left) {
            this.left = left;
        }

        boolean take() {
            if (left == 0) {
                return false;
            }
            left--;
            return true;
        }
    }

    private List<TicketToClassify> due(LocalDate from, LocalDate to, String promptId) {
        return repository.findDue(
                from,
                to,
                channelRegistry.monitoredChannelIds(),
                promptId,
                clock.instant().minus(props.failureRetryDelay()),
                props.maxAttempts());
    }

    private int attemptsLeftToday() {
        return props.maxTicketsPerDay()
                - repository.countAttemptedSince(clock.instant().minus(DAY));
    }

    record Window(LocalDate from, LocalDate to) {
        Window {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
        }
    }

    private static String encode(Window window) {
        try {
            return JOB_DATA.writeValueAsString(window);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not encode documentation analysis job " + window, e);
        }
    }

    private static @Nullable Window decode(String data) {
        try {
            return JOB_DATA.readValue(data, Window.class);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            return null;
        }
    }
}
