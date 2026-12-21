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
     * @param limit the versions of the type that may be stored over a time; one a migration seeded
     *     counts like a saved one
     * @return the version now in use
     * @throws AnalysisPromptConflictException when another version has been put in use since
     * @throws AnalysisPromptSaveLimitException when the text would be a version more than the limit allows
     */
    AnalysisPrompt replaceInUse(
            AnalysisPromptType type, @Nullable Integer expectedVersion, String content, AnalysisPromptSaveLimit limit);
}
