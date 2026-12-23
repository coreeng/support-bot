package com.coreeng.supportbot.docanalysis;

import static dev.langchain4j.model.chat.Capability.RESPONSE_FORMAT_JSON_SCHEMA;

import com.coreeng.supportbot.analysis.AnalysisPrompt;
import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.analysis.AnalysisPromptType;
import com.coreeng.supportbot.analysis.AnalysisService;
import com.coreeng.supportbot.config.ConditionalOnLlmEnabled;
import com.coreeng.supportbot.config.DocumentationAnalysisProps;
import com.coreeng.supportbot.config.LlmProps;
import com.coreeng.supportbot.docanalysis.ClassificationAnswer.Verdict;
import com.coreeng.supportbot.slack.SlackException;
import com.coreeng.supportbot.summarydata.ThreadSanitiser;
import com.coreeng.supportbot.summarydata.ThreadService;
import com.coreeng.supportbot.ticket.TicketId;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Classifies one closed ticket against the documentation an open session supplies, checks the
 * answer and saves the result or the failed attempt. A failed model call is returned unsaved, unless
 * the provider rejected the request itself, and so is a thread fetch that failed for a reason that is
 * not about the ticket.
 */
@Service
@ConditionalOnLlmEnabled
@ConditionalOnProperty(name = "documentation-analysis.enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class DocClassifier {

    static final String QUOTE_NOT_FOUND = "quote_not_found";
    static final String UNKNOWN_PAGE = "unknown_page";
    static final String NO_SUPPORT_ANSWER = "no_support_answer";
    /**
     * The model could not tell from the pages it was given, because the page that would settle the
     * question may be in an area it was not given. Not a classification: saved as a failed attempt.
     */
    public static final String UNDETERMINED = "undetermined";

    /**
     * What a result holds, as part of the prompt id. Raised when a stored field is added or the rule
     * for one changes, so that every earlier result is made again: one that an instance still running
     * the earlier code saved under the same prompt would otherwise count as current for good.
     */
    static final String RESULT_FORMAT = "2";

    static final String THREAD_UNAVAILABLE = "thread_unavailable";
    static final String EMPTY_THREAD = "empty_thread";
    static final String SOURCE_ERROR = "source_error";
    /**
     * The provider answered the classification call with a rejection of the request itself: over the
     * model's real context window, a response format it does not accept, or a content filter.
     */
    static final String PROVIDER_REJECTED = "provider_rejected";

    // The prompt asks for less than each of these; an answer over one is cut, not failed.
    static final int MAX_QUESTION_LENGTH = 500;
    static final int MAX_ANSWER_SUMMARY_LENGTH = 1000;
    static final int MAX_RATIONALE_LENGTH = 1000;
    static final int MAX_GAP_TITLE_LENGTH = 120;
    static final int MAX_TAGS = 5;
    static final int MAX_TAG_LENGTH = 50;
    static final int MAX_CLOSEST_PAGES = 3;

    private static final Pattern TAG = Pattern.compile("[a-z0-9]++(?:-[a-z0-9]++)*+");
    private static final String SUPPORT_LABEL = "[support] ";
    // Slack's answers that would meet the next ticket too: it refused the bot, went on rate limiting
    // or failed. Any other answer, known or not, is taken to be about the one thread, so that a
    // ticket whose fetch always fails uses up its attempts instead of stopping every run.
    private static final Set<String> OUTAGE_ERRORS = Set.of(
            "ratelimited",
            "invalid_auth",
            "not_authed",
            "account_inactive",
            "token_revoked",
            "token_expired",
            "missing_scope",
            "no_permission",
            "access_denied",
            "internal_error",
            "fatal_error",
            "service_unavailable",
            "request_timeout");

    private final DocClassificationModel model;
    private final ThreadService threadService;
    private final ThreadSanitiser sanitiser;
    private final AnalysisService analysisService;
    private final DocAnalysisRepository repository;
    private final DocumentationSource source;
    private final DocumentationAnalysisProps props;
    private final LlmProps llmProps;
    private final Clock clock;
    private final DocAnalysisUsage usage;

    /**
     * @throws AnalysisPromptLoadException when a prompt the analysis sends is not in use, which no
     *     ticket can get past
     * @throws RuntimeException what the thread fetch, the source or the model call threw while this
     *     thread was interrupted, with the interrupt flag still set and nothing saved; or what the
     *     repository threw when a save failed
     */
    public ClassificationOutcome classify(DocumentationSession session, TicketToClassify ticket) {
        String prompt = loadPrompt();
        String promptId = promptId(prompt);
        TicketId ticketId = ticket.ticketId();

        String thread;
        try {
            thread = threadService.getThreadAsRoleLabelledText(ticket.channelId(), ticket.threadTs());
        } catch (RuntimeException e) {
            rethrowIfInterrupted(e);
            if (isSlackOutage(e)) {
                log.warn("Could not fetch the thread of ticket {}", ticketId, e);
                return new ClassificationOutcome.ThreadFetchFailed(ticketId, promptId);
            }
            log.warn("The thread of ticket {} could not be read", ticketId, e);
            return failed(ticketId, promptId, THREAD_UNAVAILABLE, true);
        }
        if (thread.isBlank()) {
            return failed(ticketId, promptId, EMPTY_THREAD, false);
        }

        int budget = props.targetInputTokens() - TokenEstimator.estimate(thread) - TokenEstimator.estimate(prompt);
        if (budget <= 0) {
            // Not retryable: neither the thread of a closed ticket nor the prompt changes under one
            // prompt ID, so every attempt would fail the same way.
            return failed(ticketId, promptId, ContextAnswer.Failed.CONTEXT_TOO_LARGE, false);
        }

        ContextAnswer context;
        try {
            context = session.findContext(thread, budget);
        } catch (AnalysisPromptLoadException e) {
            throw e;
        } catch (RuntimeException e) {
            rethrowIfInterrupted(e);
            log.error("The documentation source failed on ticket {}", ticketId, e);
            return failed(ticketId, promptId, SOURCE_ERROR, true);
        }

        return switch (context) {
            case ContextAnswer.NotADocumentationQuestion answer ->
                saved(result(
                        ticketId,
                        promptId,
                        session,
                        DocClassification.NOT_APPLICABLE,
                        answer.question().text(),
                        answer.question().tags(),
                        "",
                        List.of(),
                        List.of(),
                        null,
                        "",
                        null,
                        answer.reason()));
            case ContextAnswer.NothingCovers answer ->
                saved(result(
                        ticketId,
                        promptId,
                        session,
                        DocClassification.MISSING,
                        answer.question().text(),
                        answer.question().tags(),
                        "",
                        List.of(),
                        List.of(),
                        null,
                        "",
                        null,
                        answer.reason()));
            case ContextAnswer.Failed failure
            when failure.reasonCode().equals(ContextAnswer.Failed.PROVIDER_ERROR) ->
                new ClassificationOutcome.ProviderFailed(ticketId, promptId);
            case ContextAnswer.Failed failure -> failed(ticketId, promptId, failure.reasonCode(), failure.retryable());
            case ContextAnswer.Pages pages ->
                pages.estimatedTokens() > budget
                        // Retryable: the pages change with each documentation commit.
                        ? failed(ticketId, promptId, ContextAnswer.Failed.CONTEXT_TOO_LARGE, true)
                        : classifyAgainst(ticketId, promptId, session, prompt, thread, pages);
        };
    }

    private ClassificationOutcome classifyAgainst(
            TicketId ticketId,
            String promptId,
            DocumentationSession session,
            String prompt,
            String thread,
            ContextAnswer.Pages pages) {
        DistilledQuestion sourceQuestion = pages.question();
        String input = ModelInput.start()
                .group(InputTag.DOCUMENTATION, docs -> pages.pages()
                        .forEach(page -> docs.part(InputTag.PAGE, "path", page.id(), page.text())))
                .part(InputTag.AREAS_SUPPLIED, String.join("\n", pages.areasSupplied()))
                .part(InputTag.AREAS_NOT_SUPPLIED, String.join("\n", pages.areasNotSupplied()))
                .part(InputTag.QUESTION, sourceQuestion == null ? "" : sourceQuestion.text())
                .part(InputTag.THREAD, thread)
                .instructions(prompt);
        // The budget counted the thread, the prompt and the pages. The lists and tags around them may
        // take the call a little over the target, which is not a hard limit.
        int estimatedTokens = TokenEstimator.estimate(input);

        int pagesSent = pages.pages().size();
        ChatResponse response;
        try {
            response = model.chatModel().chat(request(input));
        } catch (InvalidRequestException e) {
            rethrowIfInterrupted(e);
            // About this ticket's request, not the provider's health: saved, so that a ticket rejected
            // every time uses up its attempts instead of counting as a provider failure on every run.
            // Retryable, since the pages may change by the next attempt.
            usage.recordClassificationCall(source.mode(), pagesSent, estimatedTokens, null);
            log.warn("The provider rejected the classification call on ticket {}", ticketId, e);
            return failed(ticketId, promptId, PROVIDER_REJECTED, true);
        } catch (RuntimeException e) {
            rethrowIfInterrupted(e);
            usage.recordClassificationCall(source.mode(), pagesSent, estimatedTokens, null);
            log.warn("The classification call failed on ticket {}", ticketId, e);
            return new ClassificationOutcome.ProviderFailed(ticketId, promptId);
        }
        usage.recordClassificationCall(source.mode(), pagesSent, estimatedTokens, response);

        Optional<ClassificationAnswer> parsed =
                ClassificationAnswer.parse(response.aiMessage().text());
        if (parsed.isEmpty()) {
            return failed(ticketId, promptId, ContextAnswer.Failed.INVALID_RESPONSE, true);
        }
        ClassificationAnswer answer = parsed.get();
        Verdict verdict = answer.verdict();
        List<String> docPaths = pathsKept(verdict, answer.docPaths());
        String quote = EvidenceQuote.normalise(answer.evidenceQuote());
        String rejection = rejection(answer, docPaths, quote, pages, thread);
        if (rejection != null) {
            return failed(ticketId, promptId, rejection, true);
        }

        String gapPage = verdict == Verdict.MISSING ? gapPage(ticketId, answer, pages) : null;
        return saved(result(
                ticketId,
                promptId,
                session,
                classification(verdict),
                sourceQuestion != null ? sourceQuestion.text() : answer.question(),
                sourceQuestion != null ? sourceQuestion.tags() : answer.tags(),
                answer.answerSummary(),
                countedAreas(
                        pages,
                        gapPage != null
                                ? gapPage
                                : docPaths.stream().findFirst().orElse(null)),
                docPaths,
                gapPage,
                verdict == Verdict.MISSING ? answer.gapTitle() : "",
                cites(verdict) ? EvidenceQuote.stored(answer.evidenceQuote()) : null,
                answer.rationale()));
    }

    /**
     * The page a missing answer belongs on, or null when it needs a new one. A path that was not
     * supplied is taken as a page that does not exist yet and does not fail the ticket: the model
     * has then said where a new page would go, and another call would cost as much as this one.
     */
    private static @Nullable String gapPage(TicketId ticketId, ClassificationAnswer answer, ContextAnswer.Pages pages) {
        String page = answer.gapPage();
        if (page.isEmpty()) {
            return null;
        }
        if (pages.pages().stream().anyMatch(supplied -> supplied.id().equals(page))) {
            return page;
        }
        // Counted from the logs to judge the prompt. The path is model text, so it is left out.
        log.info("Ticket {} named a page that was not supplied as where its answer belongs", ticketId);
        return null;
    }

    /**
     * The areas the ticket counts under, the one to count it under first: that of the page it is
     * counted by, then the areas the context mode chose. A ticket with no such page, judged against
     * pages no mode chose by area, has no area.
     *
     * @param countedBy the page a missing answer belongs on, or else the first page the ticket names;
     *     null when it names none
     */
    private static List<String> countedAreas(ContextAnswer.Pages pages, @Nullable String countedBy) {
        List<String> areas = new ArrayList<>();
        if (countedBy != null) {
            for (DocumentationPage page : pages.pages()) {
                String area = page.area();
                if (page.id().equals(countedBy) && area != null) {
                    areas.add(area);
                }
            }
        }
        pages.areasChosen().stream().filter(area -> !areas.contains(area)).forEach(areas::add);
        return areas;
    }

    /**
     * The {@code prompt_id} a result saved now would carry.
     *
     * @throws AnalysisPromptLoadException when no classification prompt is in use
     */
    public String currentPromptId() {
        return promptId(loadPrompt());
    }

    private static void rethrowIfInterrupted(RuntimeException e) {
        if (Thread.currentThread().isInterrupted()) {
            throw e;
        }
    }

    private static boolean isSlackOutage(RuntimeException e) {
        if (!(e instanceof SlackException slack)) {
            return false;
        }
        // With a cause, Slack gave no answer and getError() is the cause's message.
        if (slack.getCause() != null) {
            return true;
        }
        String error = slack.getError();
        return error != null && OUTAGE_ERRORS.contains(error);
    }

    /**
     * The paths that are stored, which are the only ones checked: none for {@code not_applicable},
     * and for {@code missing} the first few distinct ones.
     */
    private static List<String> pathsKept(Verdict verdict, List<String> docPaths) {
        return switch (verdict) {
            case NOT_APPLICABLE, UNDETERMINED -> List.of();
            case MISSING ->
                docPaths.stream().distinct().limit(MAX_CLOSEST_PAGES).toList();
            case CORRECT, INCORRECT -> docPaths;
        };
    }

    private static boolean cites(Verdict verdict) {
        return verdict == Verdict.CORRECT || verdict == Verdict.INCORRECT;
    }

    private ChatRequest request(String input) {
        ChatRequest.Builder request = ChatRequest.builder().messages(UserMessage.from(input));
        if (model.chatModel().supportedCapabilities().contains(RESPONSE_FORMAT_JSON_SCHEMA)) {
            request.responseFormat(ClassificationAnswer.RESPONSE_FORMAT);
        }
        return request.build();
    }

    /**
     * The reason code the answer is rejected with, or null when it passes every check.
     *
     * @param docPaths the paths kept from the answer
     * @param quote the answer's quote, normalised
     */
    private static @Nullable String rejection(
            ClassificationAnswer answer,
            List<String> docPaths,
            String quote,
            ContextAnswer.Pages pages,
            String thread) {
        Verdict verdict = answer.verdict();
        if (verdict == Verdict.UNDETERMINED) {
            return UNDETERMINED;
        }
        // A thread that asks nothing is not_applicable, and may have no question to give.
        if (verdict != Verdict.NOT_APPLICABLE
                && pages.question() == null
                && answer.question().isBlank()) {
            return ContextAnswer.Failed.INVALID_RESPONSE;
        }
        Map<String, DocumentationPage> supplied =
                pages.pages().stream().collect(Collectors.toMap(DocumentationPage::id, Function.identity()));
        if (!supplied.keySet().containsAll(docPaths)) {
            return UNKNOWN_PAGE;
        }
        if (cites(verdict)) {
            if (docPaths.size() != 1) {
                return ContextAnswer.Failed.INVALID_RESPONSE;
            }
            if (quote.length() < EvidenceQuote.MIN_LENGTH || quote.length() > EvidenceQuote.MAX_LENGTH) {
                return ContextAnswer.Failed.INVALID_RESPONSE;
            }
            DocumentationPage cited = Objects.requireNonNull(supplied.get(docPaths.getFirst()));
            if (!EvidenceQuote.normalise(ModelInput.removeTags(cited.text())).contains(quote)) {
                return QUOTE_NOT_FOUND;
            }
        }
        if (verdict == Verdict.INCORRECT) {
            if (!hasSupportMessage(thread)) {
                return NO_SUPPORT_ANSWER;
            }
            if (answer.answerSummary().isBlank()) {
                return ContextAnswer.Failed.INVALID_RESPONSE;
            }
        }
        return null;
    }

    /** Each message is one line starting with its label, so a label can only open a message. */
    private static boolean hasSupportMessage(String thread) {
        return thread.startsWith(SUPPORT_LABEL) || thread.contains("\n" + SUPPORT_LABEL);
    }

    private static DocClassification classification(Verdict verdict) {
        return switch (verdict) {
            case CORRECT -> DocClassification.CORRECT;
            case MISSING -> DocClassification.MISSING;
            case INCORRECT -> DocClassification.INCORRECT;
            case NOT_APPLICABLE -> DocClassification.NOT_APPLICABLE;
            case UNDETERMINED -> throw new IllegalArgumentException("undetermined is not a classification");
        };
    }

    private DocAnalysis.Result result(
            TicketId ticketId,
            String promptId,
            DocumentationSession session,
            DocClassification classification,
            String question,
            List<String> tags,
            String answerSummary,
            List<String> productAreas,
            List<String> docPaths,
            @Nullable String gapPage,
            String gapTitle,
            @Nullable String evidenceQuote,
            String rationale) {
        String summary = stored(answerSummary, MAX_ANSWER_SUMMARY_LENGTH);
        String title = stored(gapTitle, MAX_GAP_TITLE_LENGTH);
        return new DocAnalysis.Result(
                ticketId,
                promptId,
                classification,
                props.source().selectedType().configValue(),
                session.version(),
                stored(question, MAX_QUESTION_LENGTH),
                summary.isEmpty() ? null : summary,
                tags(tags),
                productAreas,
                docPaths,
                gapPage,
                title.isEmpty() ? null : title,
                evidenceQuote,
                stored(rationale, MAX_RATIONALE_LENGTH),
                modelName(),
                clock.instant());
    }

    /**
     * Text a model wrote, as it is stored: sanitised, holding nothing the database refuses, and cut
     * to length. A source's question and reason are a model's text too.
     */
    private String stored(String text, int maxLength) {
        return ModelText.truncated(sanitiser.sanitise(ModelText.withoutControlCharacters(text)), maxLength);
    }

    /**
     * Never fails a ticket: a tag in any other form than lowercase words joined by hyphens is
     * dropped, and a longer one is cut.
     */
    private List<String> tags(List<String> tags) {
        return tags.stream()
                .map(this::tag)
                .filter(tag -> TAG.matcher(tag).matches())
                .distinct()
                .limit(MAX_TAGS)
                .toList();
    }

    private String tag(String tag) {
        String clean =
                sanitiser.sanitise(ModelText.withoutControlCharacters(tag)).toLowerCase(Locale.ROOT);
        if (clean.length() <= MAX_TAG_LENGTH) {
            return clean;
        }
        String cut = clean.substring(0, MAX_TAG_LENGTH);
        return cut.endsWith("-") ? cut.substring(0, cut.length() - 1) : cut;
    }

    private ClassificationOutcome.Classified saved(DocAnalysis.Result result) {
        repository.saveResult(result);
        log.info(
                "Ticket {} classified against the documentation as {}",
                result.ticketId(),
                result.classification().code());
        return new ClassificationOutcome.Classified(result);
    }

    private ClassificationOutcome.AttemptFailed failed(
            TicketId ticketId, String promptId, String reasonCode, boolean retryable) {
        DocAnalysis.FailedAttempt attempt = recordFailedAttempt(ticketId, promptId, reasonCode, retryable);
        log.info(
                "Ticket {} failed documentation classification: {} (attempt {})",
                ticketId,
                reasonCode,
                attempt.attempts());
        return new ClassificationOutcome.AttemptFailed(attempt);
    }

    /** Saves a failure that may be retried. */
    DocAnalysis.FailedAttempt recordFailedAttempt(TicketId ticketId, String promptId, String reasonCode) {
        return recordFailedAttempt(ticketId, promptId, reasonCode, true);
    }

    /** Counts on from the ticket's previous failed attempt under the same prompt id, and from one otherwise. */
    private DocAnalysis.FailedAttempt recordFailedAttempt(
            TicketId ticketId, String promptId, String reasonCode, boolean retryable) {
        int previous = repository
                .findByTicketId(ticketId)
                .filter(row -> row instanceof DocAnalysis.FailedAttempt
                        && row.promptId().equals(promptId))
                .map(row -> ((DocAnalysis.FailedAttempt) row).attempts())
                .orElse(0);
        DocAnalysis.FailedAttempt attempt =
                new DocAnalysis.FailedAttempt(ticketId, promptId, clock.instant(), reasonCode, previous + 1, retryable);
        repository.saveFailedAttempt(attempt);
        return attempt;
    }

    private String loadPrompt() {
        AnalysisPrompt prompt = analysisService.inUsePrompt(AnalysisPromptType.DOCUMENTATION_CLASSIFICATION);
        if (prompt == null) {
            throw new AnalysisPromptLoadException("No documentation classification prompt version is marked as in use");
        }
        return prompt.content();
    }

    private String promptId(String prompt) {
        return Fingerprint.of(
                List.of(prompt, Integer.toString(props.targetInputTokens()), source.fingerprint(), RESULT_FORMAT));
    }

    /** As the model reports itself, so the stub's output is never stamped with a real model's name. */
    private String modelName() {
        String reported = model.chatModel().defaultRequestParameters().modelName();
        return reported != null && !reported.isBlank() ? reported : llmProps.modelName();
    }
}
