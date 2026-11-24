package com.coreeng.supportbot.config;

import static java.util.stream.Collectors.joining;

import java.util.Arrays;
import java.util.Locale;

/** How pages are chosen for a thread. */
public enum ContextModeType {
    /** Every page, for every thread. */
    WHOLE,
    /** The pages of the areas a model call chooses for the thread, and those that belong to no area. */
    ROUTED;

    static final String PROPERTY = DocumentationAnalysisProps.PREFIX + ".context-mode";

    public String configValue() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    static ContextModeType parse(String value) {
        String normalized = value.replace('-', '_').toUpperCase(Locale.ROOT);
        return Arrays.stream(values())
                .filter(candidate -> candidate.name().equals(normalized))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(PROPERTY + " must be one of "
                        + Arrays.stream(values())
                                .map(ContextModeType::configValue)
                                .collect(joining(", "))
                        + " but was '" + value + "'"));
    }
}
