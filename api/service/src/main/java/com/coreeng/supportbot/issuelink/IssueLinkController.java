package com.coreeng.supportbot.issuelink;

import static com.google.common.collect.ImmutableList.toImmutableList;

import com.google.common.collect.ImmutableList;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/issue-links")
@RequiredArgsConstructor
public class IssueLinkController {
    /**
     * The longest range served, in days counting both ends: a year, the longest the Issues from Tickets tab asks for.
     */
    static final long MAX_RANGE_DAYS = 366;

    /** The range served when no dates are given: the last week, the Issues from Tickets tab's default. */
    static final long DEFAULT_RANGE_DAYS = 7;

    private final IssueLinkService issueLinkService;
    private final Clock clock;

    /**
     * Issues linked within the dates (UTC days, both inclusive), with the tickets linked to them then, the most
     * recently linked first. {@code dateTo} defaults to today and {@code dateFrom} to a week before it; the range
     * can't be longer than {@value #MAX_RANGE_DAYS} days.
     */
    @GetMapping
    public ResponseEntity<ImmutableList<LinkedIssueUI>> list(
            @RequestParam(required = false) @Nullable LocalDate dateFrom,
            @RequestParam(required = false) @Nullable LocalDate dateTo) {
        LocalDate to = dateTo != null ? dateTo : LocalDate.now(clock);
        LocalDate from = dateFrom != null ? dateFrom : to.minusDays(DEFAULT_RANGE_DAYS - 1);
        if (from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "dateFrom must not be after dateTo");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_RANGE_DAYS) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "The range must not exceed " + MAX_RANGE_DAYS + " days");
        }
        return ResponseEntity.ok(issueLinkService.listIssues(from, to).stream()
                .map(issue -> new LinkedIssueUI(
                        issue.issue().url(), issue.issue().label(), issue.lastLinkedAt(), issue.tickets()))
                .collect(toImmutableList()));
    }

    public record LinkedIssueUI(
            String url, String label, Instant lastLinkedAt, ImmutableList<LinkedIssue.LinkedTicket> tickets) {}
}
