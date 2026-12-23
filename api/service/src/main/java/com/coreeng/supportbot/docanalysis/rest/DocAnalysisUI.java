package com.coreeng.supportbot.docanalysis.rest;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The Documentation Analysis page payload. Every figure covers the closed tickets raised in the
 * window in a monitored channel, and only results under the current prompt.
 *
 * @param from first day of the window (inclusive)
 * @param to last day of the window (inclusive)
 * @param areas the classification counts per area each ticket counts under; tickets not yet
 *     classified have no area and are counted only in {@code counts}
 * @param citedPages {@code correct} and {@code incorrect} results by the page they cite
 * @param missingByArea {@code missing} results by the area they count under
 * @param gaps the {@code missing} and {@code incorrect} results by the page that needs work, the
 *     gap with the most tickets first. A gap is not stored: it is the results of the window that
 *     name the same page, so it holds no ticket raised outside the window
 * @param results {@code incorrect} first, then {@code missing}, {@code correct} and {@code
 *     not_applicable}; newest ticket first within each
 * @param documentation what the source holds now; absent when it holds nothing yet
 * @param contextMode how pages were chosen for the results shown: {@code whole} or {@code routed}.
 *     Under {@code routed}, a ticket with no area is one for which the routing call picked none:
 *     it was judged without any area's pages being read
 */
public record DocAnalysisUI(
        LocalDate from,
        LocalDate to,
        String contextMode,
        CountsUI counts,
        List<AreaCountsUI> areas,
        List<PageGroupUI> citedPages,
        List<AreaGroupUI> missingByArea,
        List<GapUI> gaps,
        List<ResultUI> results,
        RunUI run,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable DocumentationUI documentation) {

    /**
     * @param total closed tickets in the window
     * @param unclassified those without a current result, so that the classifications and this sum
     *     to {@code total}
     * @param failed those of {@code unclassified} whose last attempt failed
     * @param undetermined those of {@code failed} whose last attempt was {@code undetermined}: the
     *     model could not tell from the areas it was given, so under {@code routed} the areas
     *     picked missed the answer. A ticket that succeeds on a later attempt is no longer counted
     * @param docsChanged the classified tickets whose result has {@code docsChanged}
     */
    public record CountsUI(
            long total,
            long correct,
            long missing,
            long incorrect,
            long notApplicable,
            long unclassified,
            long failed,
            long undetermined,
            long docsChanged) {}

    /** @param area absent for the tickets that count under no area */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AreaCountsUI(
            @Nullable String area, long total, long correct, long missing, long incorrect, long notApplicable) {}

    /** @param ticketIds in the order of {@code results} */
    public record PageGroupUI(String page, long count, long correct, long incorrect, List<String> ticketIds) {}

    /**
     * @param area absent for the tickets that count under no area
     * @param ticketIds in the order of {@code results}
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AreaGroupUI(@Nullable String area, long count, List<String> ticketIds) {}

    /**
     * The tickets that need work on one page, or that need a new page in one area.
     *
     * @param kind {@code missing} or {@code incorrect}
     * @param page the page that needs work: for {@code missing} the one the answers should be added
     *     to, for {@code incorrect} the one cited. Absent when the tickets need a page that does not
     *     exist yet
     * @param area sent only without a {@code page}: the area the tickets count under; absent for
     *     none
     * @param ticketIds in the order of {@code results}
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record GapUI(
            String kind, @Nullable String page, @Nullable String area, long count, List<String> ticketIds) {}

    /**
     * @param ticketId the ticket, as a string to match the rest of the UI's ticket handling
     * @param channelId the Slack channel of the thread
     * @param queryTs the Slack timestamp of the thread's opening message
     * @param raisedAt when the ticket was raised
     * @param classification {@code correct}, {@code missing}, {@code incorrect} or {@code
     *     not_applicable}
     * @param answerSummary what support answered, when the model gave it
     * @param docPaths for {@code correct} and {@code incorrect} the one page cited; for {@code
     *     missing} the closest pages, if any; empty for {@code not_applicable}
     * @param gapPage for {@code missing}, the page the answer should be added to; absent when it
     *     needs a page that does not exist yet
     * @param gapTitle for {@code missing}, a heading for what should be written, when the model gave
     *     one
     * @param evidenceQuote the quoted passage of the cited page, for {@code correct} and {@code
     *     incorrect}
     * @param area the area the ticket counts under; absent for none
     * @param areas the areas the ticket counts under, {@code area} first
     * @param docsVersion the documentation version the result was made against
     * @param docsChanged true when the source now holds another version than {@code docsVersion}:
     *     a page may have been added, changed or removed since, so a {@code missing} result may be
     *     answered now and {@code docPaths} may name pages that changed. A result is not made again
     *     for a new documentation version; false when the source holds nothing yet
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ResultUI(
            String ticketId,
            String channelId,
            String queryTs,
            Instant raisedAt,
            String classification,
            String question,
            @Nullable String answerSummary,
            List<String> tags,
            List<String> docPaths,
            @Nullable String gapPage,
            @Nullable String gapTitle,
            @Nullable String evidenceQuote,
            String rationale,
            @Nullable String area,
            List<String> areas,
            @Nullable String docsVersion,
            boolean docsChanged,
            Instant analysedAt) {}

    /**
     * @param state {@code running}, {@code busy}, {@code idle}, {@code source_unavailable}, {@code
     *     provider_outage}, {@code provider_rejecting}, {@code slack_outage}, {@code
     *     daily_limit_reached}, {@code failed} or {@code no_prompt}. {@code provider_rejecting}: the
     *     provider rejected every request of five tickets in a row, so the model, a gateway in front
     *     of it or a setting needs fixing; waiting alone will not help
     * @param progress present when running, and when busy with a run this instance holds
     * @param reason present when the source is unavailable; safe to show
     * @param retryAt present when a run stopped for anything but the daily limit: no run starts before
     *     it
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RunUI(
            String state,
            @Nullable ProgressUI progress,
            @Nullable String reason,
            @Nullable Instant retryAt) {}

    /**
     * @param from first day of the run's window
     * @param to last day of the run's window
     * @param done tickets attempted so far
     * @param total tickets due when the run started; zero until it has counted them
     */
    public record ProgressUI(LocalDate from, LocalDate to, int done, int total) {}

    /**
     * @param version the version the source holds; its meaning belongs to the source
     * @param refreshedAt when the source last refreshed what it holds
     */
    public record DocumentationUI(String version, Instant refreshedAt) {}
}
