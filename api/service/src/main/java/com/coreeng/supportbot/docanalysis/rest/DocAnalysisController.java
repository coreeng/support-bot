package com.coreeng.supportbot.docanalysis.rest;

import com.coreeng.supportbot.config.ConditionalOnLlmEnabled;
import com.coreeng.supportbot.docanalysis.DocAnalysisReportService;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Documentation Analysis page endpoint. Serving it can start a run over the window, so its roles
 * are those of {@code /summary}. So are its window rules, but for a window that ends after today or
 * starts before {@link #EARLIEST_DAY}, which is refused.
 */
@RestController
@RequestMapping("/documentation-analysis")
@ConditionalOnLlmEnabled
@ConditionalOnProperty(name = "documentation-analysis.enabled", havingValue = "true")
@RequiredArgsConstructor
public class DocAnalysisController {

    private static final int DEFAULT_WINDOW_DAYS = 14;
    private static final long MAX_WINDOW_DAYS = 92;
    /**
     * Earliest day a window may start on. It keeps far-off years out of the date arithmetic and the
     * database query, which would otherwise fail as a server error, and lies before any ticket.
     */
    static final LocalDate EARLIEST_DAY = LocalDate.of(2000, 1, 1);

    private final DocAnalysisReportService reportService;
    private final DocAnalysisMapper mapper;
    private final Clock clock;

    /**
     * @param from first day of the window; defaults with {@code to} to the last 14 days
     * @param to last day of the window; defaults to yesterday, and may be today at the latest: a run
     *     over days still to come would only be started again as their tickets close
     */
    @GetMapping
    public DocAnalysisUI getDocumentationAnalysis(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) @Nullable LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) @Nullable LocalDate to) {
        LocalDate today = LocalDate.now(clock);
        LocalDate resolvedTo = to != null ? to : today.minusDays(1);
        if (resolvedTo.isAfter(today)) {
            throw new InvalidDocAnalysisWindowException(
                    "'to' (" + resolvedTo + ") must not be after today (" + today + ")");
        }
        if (resolvedTo.isBefore(EARLIEST_DAY) || (from != null && from.isBefore(EARLIEST_DAY))) {
            throw new InvalidDocAnalysisWindowException("The window must not start before " + EARLIEST_DAY);
        }
        LocalDate resolvedFrom = from != null ? from : resolvedTo.minusDays(DEFAULT_WINDOW_DAYS - 1L);

        if (resolvedTo.isBefore(resolvedFrom)) {
            throw new InvalidDocAnalysisWindowException(
                    "'to' (" + resolvedTo + ") must not be before 'from' (" + resolvedFrom + ")");
        }
        if (ChronoUnit.DAYS.between(resolvedFrom, resolvedTo) + 1 > MAX_WINDOW_DAYS) {
            throw new InvalidDocAnalysisWindowException(
                    "The window must not exceed " + MAX_WINDOW_DAYS + " days (about one quarter)");
        }

        return mapper.mapToUI(reportService.report(resolvedFrom, resolvedTo));
    }
}
