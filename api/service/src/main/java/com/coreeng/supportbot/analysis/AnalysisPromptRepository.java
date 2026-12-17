package com.coreeng.supportbot.analysis;

import org.jspecify.annotations.Nullable;

public interface AnalysisPromptRepository {

    /**
     * Finds the prompt version currently marked {@code is_in_use} for the given type. At most one row
     * per type can hold that flag, enforced by a partial unique index.
     *
     * @param type the kind of prompt to load
     * @return the in-use prompt of that type, or null if no version is marked as in use
     */
    @Nullable AnalysisPrompt findInUse(AnalysisPromptType type);

    /**
     * Puts the text in use as the type's next version, and takes the previous version out of use.
     * Earlier versions are kept. Text equal to the version in use adds no version.
     *
     * @param expectedVersion the version in use when the text was written, or null when none was
     * @return the version now in use
     * @throws AnalysisPromptConflictException when another version has been put in use since
     */
    AnalysisPrompt replaceInUse(AnalysisPromptType type, @Nullable Integer expectedVersion, String content);
}
