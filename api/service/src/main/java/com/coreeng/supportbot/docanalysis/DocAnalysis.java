package com.coreeng.supportbot.docanalysis;

import com.coreeng.supportbot.ticket.TicketId;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** A ticket's row in {@code doc_analysis}: its result, or its last failed attempt. */
public sealed interface DocAnalysis {

    TicketId ticketId();

    /**
     * The whole identity of the analysis the row was made under: a fingerprint of the classification
     * prompt, {@code documentation-analysis.target-input-tokens}, {@link DocumentationSource#fingerprint()}
     * and the format of a result.
     * A row counts only while this matches the one in use; there is no other staleness check.
     */
    String promptId();

    /**
     * @param docsVersion the {@link DocumentationSession#version()} the result was made against
     * @param productAreas the areas the ticket counts under, the one it is counted under first: that
     *     of {@code gapPage} when there is one, or else of the first of {@code docPaths}; empty when it
     *     counts under none
     * @param docPaths the page identifiers as the documentation source gave them: for {@code correct}
     *     and {@code incorrect} the one page cited; for {@code missing} the closest pages, if any
     * @param gapPage for {@code missing}, the page the answer should be added to; null when it needs a
     *     page that does not exist yet, and for every other classification
     * @param gapTitle for {@code missing}, a heading for what should be written; null when the model
     *     gave none, and for every other classification
     */
    record Result(
            TicketId ticketId,
            String promptId,
            DocClassification classification,
            String source,
            String docsVersion,
            String question,
            @Nullable String answerSummary,
            List<String> tags,
            List<String> productAreas,
            List<String> docPaths,
            @Nullable String gapPage,
            @Nullable String gapTitle,
            @Nullable String evidenceQuote,
            String rationale,
            String model,
            Instant analysedAt)
            implements DocAnalysis {

        public Result {
            tags = List.copyOf(tags);
            productAreas = List.copyOf(productAreas);
            docPaths = List.copyOf(docPaths);
        }
    }

    /**
     * @param reasonCode a fixed code, never model or provider text
     * @param attempts failed attempts under {@code promptId}, this one included
     * @param retryable false when another attempt under the same {@code promptId}, so with the same prompt,
     *     settings and documentation source, cannot help
     */
    record FailedAttempt(
            TicketId ticketId, String promptId, Instant failedAt, String reasonCode, int attempts, boolean retryable)
            implements DocAnalysis {}
}
