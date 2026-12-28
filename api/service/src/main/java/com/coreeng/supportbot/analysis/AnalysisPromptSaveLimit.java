package com.coreeng.supportbot.analysis;

import java.time.Instant;

/**
 * How many versions of a prompt type may be stored over a time, whoever stored them: a save that
 * would make one more is refused.
 *
 * @param max the most versions of the type created after {@code since}
 */
public record AnalysisPromptSaveLimit(int max, Instant since) {}
