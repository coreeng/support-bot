package com.coreeng.supportbot.docanalysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.coreeng.supportbot.config.SlackChannelRegistry;
import com.coreeng.supportbot.config.SlackTicketsProps;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunService.StartResult;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunServiceTest.MutableClock;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunState.StopReason;
import com.coreeng.supportbot.ticket.TicketId;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * Runs against a repository that keeps what is saved, so that the daily limit and the attempts are
 * read back from the rows the runs leave, as in the database.
 */
class DocAnalysisRunDailyLimitTest {

    private static final LocalDate FROM = LocalDate.of(2026, 11, 2);
    private static final LocalDate TO = LocalDate.of(2026, 11, 15);
    private static final String CHANNEL = "C123";
    private static final String PROMPT_ID = "prompt-1";
    private static final Instant NOW = Instant.parse("2026-11-20T10:00:00Z");
    private static final int DAILY_LIMIT = 12;

    private final InMemoryDocAnalysisRepository repository = new InMemoryDocAnalysisRepository();
    private final DocClassifier classifier = mock(DocClassifier.class);
    private final MutableClock clock = new MutableClock(NOW);
    private final List<TicketId> classified = new ArrayList<>();
    private final DocAnalysisRunService service = new DocAnalysisRunService(
            new InMemoryAsyncJobRepository(),
            repository,
            classifier,
            new StubDocumentationSource(),
            new SlackChannelRegistry(
                    new SlackTicketsProps(CHANNEL, List.of(), "eyes", "ticket", "white_check_mark", "rocket")),
            DocAnalysisRunServiceTest.props(DAILY_LIMIT),
            DocAnalysisRunServiceTest.llmProps(),
            Runnable::run,
            clock,
            new DocAnalysisUsage(new SimpleMeterRegistry()),
            duration -> {});

    @Test
    void outageStopsKeepCountingTowardsTheDailyLimitAndNeverUseUpATicketsAttempts() {
        repository.tickets = IntStream.rangeClosed(1, 30)
                .mapToObj(id -> new TicketToClassify(new TicketId(id), CHANNEL, "1700000000." + id))
                .toList();
        when(classifier.currentPromptId()).thenReturn(PROMPT_ID);
        when(classifier.classify(any(), any())).thenAnswer(invocation -> {
            TicketToClassify ticket = invocation.getArgument(1);
            classified.add(ticket.ticketId());
            return new ClassificationOutcome.ProviderFailed(ticket.ticketId(), PROMPT_ID);
        });
        when(classifier.recordFailedAttempt(any(), anyString(), anyString())).thenAnswer(invocation -> {
            TicketId ticketId = invocation.getArgument(0);
            int previous = repository
                    .findByTicketId(ticketId)
                    .map(row -> ((DocAnalysis.FailedAttempt) row).attempts())
                    .orElse(0);
            DocAnalysis.FailedAttempt attempt = new DocAnalysis.FailedAttempt(
                    ticketId, PROMPT_ID, clock.instant(), invocation.getArgument(2), previous + 1, true);
            repository.saveFailedAttempt(attempt);
            return attempt;
        });

        // Every run stops for the provider; the next starts once the hold-off has passed.
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.STARTED);
        assertThat(service.state().stopped()).isInstanceOf(StopReason.ProviderOutage.class);
        clock.set(NOW.plus(Duration.ofMinutes(15)));
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.STARTED);
        assertThat(service.state().stopped()).isInstanceOf(StopReason.ProviderOutage.class);
        clock.set(NOW.plus(Duration.ofMinutes(30)));
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.STARTED);
        assertThat(service.state().stopped()).isEqualTo(new StopReason.DailyLimitReached());
        clock.set(NOW.plus(Duration.ofMinutes(45)));
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.DAILY_LIMIT_REACHED);

        // Each run moved on to tickets not yet tried, and stopped at the limit.
        assertThat(classified.stream().distinct())
                .containsExactlyElementsOf(IntStream.rangeClosed(1, DAILY_LIMIT)
                        .mapToObj(TicketId::new)
                        .toList());
        assertThat(repository.countAttemptedSince(clock.instant().minus(Duration.ofHours(24))))
                .isEqualTo(DAILY_LIMIT);

        // A day later the first tickets are due again, and another outage leaves them on one attempt.
        clock.set(NOW.plus(Duration.ofHours(25)));
        assertThat(service.start(FROM, TO)).isEqualTo(StartResult.STARTED);
        assertThat(service.state().stopped()).isInstanceOf(StopReason.ProviderOutage.class);
        IntStream.rangeClosed(1, 5).forEach(id -> assertThat(repository.findByTicketId(new TicketId(id)))
                .get()
                .extracting(row -> ((DocAnalysis.FailedAttempt) row).attempts())
                .isEqualTo(1));
    }

    /** Rows as {@link JdbcDocAnalysisRepository} keeps them, over a fixed list of closed tickets in the window. */
    private static final class InMemoryDocAnalysisRepository implements DocAnalysisRepository {

        private final Map<TicketId, DocAnalysis> rows = new HashMap<>();
        private List<TicketToClassify> tickets = List.of();

        @Override
        public void saveResult(DocAnalysis.Result result) {
            rows.put(result.ticketId(), result);
        }

        @Override
        public void saveFailedAttempt(DocAnalysis.FailedAttempt attempt) {
            rows.put(attempt.ticketId(), attempt);
        }

        @Override
        public Optional<DocAnalysis> findByTicketId(TicketId ticketId) {
            return Optional.ofNullable(rows.get(ticketId));
        }

        @Override
        public List<TicketToClassify> findDue(
                LocalDate from,
                LocalDate to,
                Collection<String> channelIds,
                String promptId,
                Instant failedBefore,
                int maxAttempts) {
            return tickets.stream()
                    .filter(ticket -> {
                        DocAnalysis row = rows.get(ticket.ticketId());
                        return row == null
                                || !row.promptId().equals(promptId)
                                || (row instanceof DocAnalysis.FailedAttempt failed
                                        && failed.retryable()
                                        && !failed.failedAt().isAfter(failedBefore)
                                        && failed.attempts() < maxAttempts);
                    })
                    .toList();
        }

        /** Every ticket is raised at {@link #NOW}: the window is the caller's to choose. */
        @Override
        public List<WindowTicket> findWindow(LocalDate from, LocalDate to, Collection<String> channelIds) {
            return tickets.stream()
                    .map(ticket -> new WindowTicket(
                            ticket.ticketId(), ticket.channelId(), ticket.threadTs(), NOW, rows.get(ticket.ticketId())))
                    .toList();
        }

        @Override
        public int countAttemptedSince(Instant since) {
            return (int) rows.values().stream()
                    .filter(row -> switch (row) {
                        case DocAnalysis.Result result -> !result.analysedAt().isBefore(since);
                        case DocAnalysis.FailedAttempt failed ->
                            !failed.failedAt().isBefore(since);
                    })
                    .count();
        }

        @Override
        public void giveBackAttempts(Collection<TicketId> ticketIds, Collection<String> reasonCodes) {
            for (TicketId ticketId : ticketIds) {
                if (rows.get(ticketId) instanceof DocAnalysis.FailedAttempt failed
                        && reasonCodes.contains(failed.reasonCode())
                        && failed.attempts() > 1) {
                    rows.put(
                            ticketId,
                            new DocAnalysis.FailedAttempt(
                                    ticketId,
                                    failed.promptId(),
                                    failed.failedAt(),
                                    failed.reasonCode(),
                                    failed.attempts() - 1,
                                    failed.retryable()));
                }
            }
        }
    }
}
