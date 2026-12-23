package com.coreeng.supportbot.docanalysis.rest;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toList;

import com.coreeng.supportbot.docanalysis.DocAnalysis;
import com.coreeng.supportbot.docanalysis.DocAnalysisReport;
import com.coreeng.supportbot.docanalysis.DocAnalysisReport.RunStatus;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunState.Progress;
import com.coreeng.supportbot.docanalysis.DocAnalysisRunState.StopReason;
import com.coreeng.supportbot.docanalysis.DocClassification;
import com.coreeng.supportbot.docanalysis.DocClassifier;
import com.coreeng.supportbot.docanalysis.SourceStatus;
import com.coreeng.supportbot.docanalysis.WindowTicket;
import com.coreeng.supportbot.docanalysis.rest.DocAnalysisUI.AreaCountsUI;
import com.coreeng.supportbot.docanalysis.rest.DocAnalysisUI.AreaGroupUI;
import com.coreeng.supportbot.docanalysis.rest.DocAnalysisUI.CountsUI;
import com.coreeng.supportbot.docanalysis.rest.DocAnalysisUI.DocumentationUI;
import com.coreeng.supportbot.docanalysis.rest.DocAnalysisUI.GapUI;
import com.coreeng.supportbot.docanalysis.rest.DocAnalysisUI.PageGroupUI;
import com.coreeng.supportbot.docanalysis.rest.DocAnalysisUI.ProgressUI;
import com.coreeng.supportbot.docanalysis.rest.DocAnalysisUI.ResultUI;
import com.coreeng.supportbot.docanalysis.rest.DocAnalysisUI.RunUI;
import com.coreeng.supportbot.summarydata.ThreadSanitiser;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Maps a window's report onto the wire shape, counting and grouping its results.
 *
 * <p>The text a model wrote is sanitised again as it is read, so that a sanitisation pattern added
 * after a result was saved applies to it too.
 */
@Component
@RequiredArgsConstructor
public class DocAnalysisMapper {

    private static final List<DocClassification> LISTING_ORDER = List.of(
            DocClassification.INCORRECT,
            DocClassification.MISSING,
            DocClassification.CORRECT,
            DocClassification.NOT_APPLICABLE);

    private static final Comparator<Classified> LISTING = Comparator.<Classified>comparingInt(
                    classified -> LISTING_ORDER.indexOf(classified.result().classification()))
            .thenComparing(classified -> classified.ticket().raisedAt(), Comparator.reverseOrder())
            .thenComparing(classified -> classified.ticket().ticketId().id(), Comparator.reverseOrder());

    private final ThreadSanitiser sanitiser;

    public DocAnalysisUI mapToUI(DocAnalysisReport report) {
        @Nullable String currentDocsVersion =
                report.documentation() == null ? null : report.documentation().version();
        List<Classified> classified = report.tickets().stream()
                .flatMap(ticket -> ticket.analysis() instanceof DocAnalysis.Result result
                        ? Stream.of(new Classified(ticket, result))
                        : Stream.empty())
                .sorted(LISTING)
                .toList();
        return new DocAnalysisUI(
                report.from(),
                report.to(),
                report.contextMode(),
                counts(report.tickets(), classified, currentDocsVersion),
                areaCounts(classified),
                citedPages(classified),
                missingByArea(classified),
                gaps(classified),
                classified.stream()
                        .map(each -> result(each, currentDocsVersion))
                        .toList(),
                run(report.run()),
                documentation(report.documentation()));
    }

    private static CountsUI counts(
            List<WindowTicket> tickets, List<Classified> classified, @Nullable String currentDocsVersion) {
        return new CountsUI(
                tickets.size(),
                count(classified, DocClassification.CORRECT),
                count(classified, DocClassification.MISSING),
                count(classified, DocClassification.INCORRECT),
                count(classified, DocClassification.NOT_APPLICABLE),
                (long) tickets.size() - classified.size(),
                tickets.stream()
                        .filter(ticket -> ticket.analysis() instanceof DocAnalysis.FailedAttempt)
                        .count(),
                tickets.stream()
                        .filter(ticket -> ticket.analysis() instanceof DocAnalysis.FailedAttempt failed
                                && failed.reasonCode().equals(DocClassifier.UNDETERMINED))
                        .count(),
                classified.stream()
                        .filter(each -> docsChanged(each.result(), currentDocsVersion))
                        .count());
    }

    private static List<AreaCountsUI> areaCounts(List<Classified> classified) {
        return byArea(classified.stream()).stream()
                .map(group -> new AreaCountsUI(
                        group.getKey().orElse(null),
                        group.getValue().size(),
                        count(group.getValue(), DocClassification.CORRECT),
                        count(group.getValue(), DocClassification.MISSING),
                        count(group.getValue(), DocClassification.INCORRECT),
                        count(group.getValue(), DocClassification.NOT_APPLICABLE)))
                .toList();
    }

    private static List<PageGroupUI> citedPages(List<Classified> classified) {
        Map<String, List<Classified>> byPage = classified.stream()
                .filter(each -> each.is(DocClassification.CORRECT) || each.is(DocClassification.INCORRECT))
                .filter(each -> !each.result().docPaths().isEmpty())
                .collect(groupingBy(each -> each.result().docPaths().getFirst(), LinkedHashMap::new, toList()));
        return byPage.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, List<Classified>>>comparingInt(
                                group -> -group.getValue().size())
                        .thenComparing(Map.Entry::getKey))
                .map(group -> new PageGroupUI(
                        group.getKey(),
                        group.getValue().size(),
                        count(group.getValue(), DocClassification.CORRECT),
                        count(group.getValue(), DocClassification.INCORRECT),
                        ticketIds(group.getValue())))
                .toList();
    }

    private static List<AreaGroupUI> missingByArea(List<Classified> classified) {
        return byArea(classified.stream().filter(each -> each.is(DocClassification.MISSING))).stream()
                .map(group -> new AreaGroupUI(
                        group.getKey().orElse(null), group.getValue().size(), ticketIds(group.getValue())))
                .toList();
    }

    /**
     * Largest gap first; among equals the gaps with a page before those without, by name, and a
     * page's conflicts before its missing answers.
     */
    private static List<GapUI> gaps(List<Classified> classified) {
        Map<Gap, List<Classified>> byGap = classified.stream()
                .filter(each -> each.gap().isPresent())
                .collect(groupingBy(each -> each.gap().orElseThrow(), LinkedHashMap::new, toList()));
        return byGap.entrySet().stream()
                .sorted(Comparator.<Map.Entry<Gap, List<Classified>>>comparingInt(
                                group -> -group.getValue().size())
                        .thenComparing(group -> group.getKey().page() == null)
                        .thenComparing(group -> group.getKey().name())
                        .thenComparing(
                                group -> LISTING_ORDER.indexOf(group.getKey().kind())))
                .map(group -> new GapUI(
                        group.getKey().kind().code(),
                        group.getKey().page(),
                        group.getKey().area(),
                        group.getValue().size(),
                        ticketIds(group.getValue())))
                .toList();
    }

    /** Largest group first, by name among equals, and the tickets with no area last. */
    private static List<Map.Entry<Optional<String>, List<Classified>>> byArea(Stream<Classified> classified) {
        Function<Classified, Optional<String>> area = Classified::area;
        Map<Optional<String>, List<Classified>> groups =
                classified.collect(groupingBy(area, LinkedHashMap::new, toList()));
        return groups.entrySet().stream()
                .sorted(Comparator.<Map.Entry<Optional<String>, List<Classified>>, Boolean>comparing(
                                group -> group.getKey().isEmpty())
                        .thenComparingInt(group -> -group.getValue().size())
                        .thenComparing(group -> group.getKey().orElse("")))
                .toList();
    }

    private static long count(List<Classified> classified, DocClassification classification) {
        return classified.stream().filter(each -> each.is(classification)).count();
    }

    private static List<String> ticketIds(List<Classified> classified) {
        return classified.stream().map(Classified::ticketId).toList();
    }

    private ResultUI result(Classified classified, @Nullable String currentDocsVersion) {
        WindowTicket ticket = classified.ticket();
        DocAnalysis.Result result = classified.result();
        String answerSummary = result.answerSummary() == null ? null : sanitiser.sanitise(result.answerSummary());
        return new ResultUI(
                classified.ticketId(),
                ticket.channelId(),
                ticket.threadTs(),
                ticket.raisedAt(),
                result.classification().code(),
                sanitiser.sanitise(result.question()),
                answerSummary == null || answerSummary.isEmpty() ? null : answerSummary,
                result.tags().stream()
                        .map(sanitiser::sanitise)
                        .filter(tag -> !tag.isEmpty())
                        .distinct()
                        .toList(),
                result.docPaths(),
                result.gapPage(),
                gapTitle(result),
                result.evidenceQuote(),
                sanitiser.sanitise(result.rationale()),
                classified.area().orElse(null),
                result.productAreas(),
                result.docsVersion(),
                docsChanged(result, currentDocsVersion),
                result.analysedAt());
    }

    private @Nullable String gapTitle(DocAnalysis.Result result) {
        String title = result.gapTitle() == null ? "" : sanitiser.sanitise(result.gapTitle());
        return title.isEmpty() ? null : title;
    }

    /** False when the source holds nothing yet, so there is no version to compare with. */
    private static boolean docsChanged(DocAnalysis.Result result, @Nullable String currentDocsVersion) {
        return currentDocsVersion != null && !Objects.equals(result.docsVersion(), currentDocsVersion);
    }

    private static RunUI run(RunStatus status) {
        return switch (status) {
            case RunStatus.Running running -> new RunUI("running", progress(running.progress()), null, null);
            case RunStatus.Busy busy -> new RunUI("busy", progress(busy.progress()), null, null);
            case RunStatus.Idle _ -> new RunUI("idle", null, null, null);
            case RunStatus.NoPrompt _ -> new RunUI("no_prompt", null, null, null);
            case RunStatus.Stopped stopped ->
                switch (stopped.reason()) {
                    case StopReason.SourceUnavailable unavailable ->
                        new RunUI("source_unavailable", null, unavailable.reason(), unavailable.retryAt());
                    case StopReason.ProviderOutage outage -> new RunUI("provider_outage", null, null, outage.retryAt());
                    case StopReason.ProviderRejecting rejecting ->
                        new RunUI("provider_rejecting", null, null, rejecting.retryAt());
                    case StopReason.SlackOutage outage -> new RunUI("slack_outage", null, null, outage.retryAt());
                    case StopReason.DailyLimitReached _ -> new RunUI("daily_limit_reached", null, null, null);
                    case StopReason.Failed failed -> new RunUI("failed", null, null, failed.retryAt());
                };
        };
    }

    private static @Nullable ProgressUI progress(@Nullable Progress progress) {
        return progress == null
                ? null
                : new ProgressUI(progress.from(), progress.to(), progress.done(), progress.total());
    }

    private static @Nullable DocumentationUI documentation(@Nullable SourceStatus status) {
        return status == null ? null : new DocumentationUI(status.version(), status.refreshedAt());
    }

    private record Classified(WindowTicket ticket, DocAnalysis.Result result) {

        boolean is(DocClassification classification) {
            return result.classification() == classification;
        }

        Optional<String> area() {
            return result.productAreas().stream().findFirst();
        }

        String ticketId() {
            return String.valueOf(ticket.ticketId().id());
        }

        /** Empty for a result that names no documentation to work on. */
        Optional<Gap> gap() {
            return switch (result.classification()) {
                case INCORRECT ->
                    result.docPaths().stream()
                            .findFirst()
                            .map(page -> new Gap(DocClassification.INCORRECT, page, null));
                case MISSING ->
                    Optional.of(
                            result.gapPage() != null
                                    ? new Gap(DocClassification.MISSING, result.gapPage(), null)
                                    : new Gap(DocClassification.MISSING, null, area().orElse(null)));
                case CORRECT, NOT_APPLICABLE -> Optional.empty();
            };
        }
    }

    /**
     * What tickets must share to be one gap: the page that needs work, or, when the answer needs a
     * page that does not exist yet, the area it counts under.
     */
    private record Gap(
            DocClassification kind,
            @Nullable String page,
            @Nullable String area) {

        String name() {
            return page != null ? page : area != null ? area : "";
        }
    }
}
