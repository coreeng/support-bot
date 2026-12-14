package com.coreeng.supportbot.docanalysis;

import java.time.Instant;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * What the documentation analysis run is doing, as this instance knows it.
 *
 * @param active the run in progress, null when none is
 * @param stopped why the last run stopped early or the last start was refused; null when it
 *     finished, while a run is active, and after a restart
 */
public record DocAnalysisRunState(
        @Nullable Progress active, @Nullable StopReason stopped) {

    public static final DocAnalysisRunState IDLE = new DocAnalysisRunState(null, null);

    public boolean running() {
        return active != null;
    }

    /**
     * @param done tickets attempted so far, whatever came of them
     * @param total tickets that were due when the run started; zero until it has looked
     */
    public record Progress(LocalDate from, LocalDate to, int done, int total) {}

    public sealed interface StopReason {

        /** The time before which no run starts; null when the reason holds none off. */
        default @Nullable Instant retryAt() {
            return null;
        }

        /**
         * The documentation could not be opened; no run starts before {@code retryAt}.
         *
         * @param reason the source's own, safe to show
         */
        record SourceUnavailable(String reason, Instant retryAt) implements StopReason {}

        /**
         * Five tickets in a row failed on the provider, or were rejected by it, not all rejected: it
         * is likely to recover by itself. No run starts before {@code retryAt}.
         */
        record ProviderOutage(Instant retryAt) implements StopReason {}

        /**
         * The provider rejected five tickets' requests in a row: the model, a gateway in front of it
         * or a setting refuses them, and waiting alone will not change that. No run starts before
         * {@code retryAt}.
         */
        record ProviderRejecting(Instant retryAt) implements StopReason {}

        /**
         * A Slack outage kept threads from being fetched: three in a row, which stopped the run, or
         * fewer by its end. No run starts before {@code retryAt}.
         */
        record SlackOutage(Instant retryAt) implements StopReason {}

        record DailyLimitReached() implements StopReason {}

        /** Anything else; the cause is in the server log only. No run starts before {@code retryAt}. */
        record Failed(Instant retryAt) implements StopReason {}
    }
}
