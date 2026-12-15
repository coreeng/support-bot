package com.coreeng.supportbot.docanalysis;

import com.coreeng.supportbot.ticket.TicketId;

/** What classifying one ticket came to. */
public sealed interface ClassificationOutcome {

    /** The result was saved. */
    record Classified(DocAnalysis.Result result) implements ClassificationOutcome {}

    /** The failed attempt was saved. */
    record AttemptFailed(DocAnalysis.FailedAttempt attempt) implements ClassificationOutcome {}

    /**
     * A model call failed, in the classification call or in the source, for a reason that is not
     * about this ticket's request: a timeout, a rate limit, a server, network or authentication
     * error. Nothing was saved: whether to try again, and what to record if not, is the caller's
     * decision.
     */
    record ProviderFailed(TicketId ticketId, String promptId) implements ClassificationOutcome {}

    /**
     * The thread could not be fetched because of a Slack outage: Slack refused the bot's token or a
     * scope, went on rate limiting, failed or could not be reached. Nothing was saved and no attempt
     * was counted: the next ticket would fail the same way, so whether to carry on is the caller's
     * decision.
     */
    record ThreadFetchFailed(TicketId ticketId, String promptId) implements ClassificationOutcome {}
}
