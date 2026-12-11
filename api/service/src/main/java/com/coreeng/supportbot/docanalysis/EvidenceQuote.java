package com.coreeng.supportbot.docanalysis;

import java.util.regex.Pattern;

/** The form in which a quoted passage is compared with its page and stored. */
public final class EvidenceQuote {

    public static final int MAX_LENGTH = 200;

    private static final Pattern EMPHASIS = Pattern.compile("[*_`]");
    // \s alone leaves a non-breaking space and the other Unicode separators in place.
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\u0085\\p{Z}]+");

    private EvidenceQuote() {}

    /**
     * Line breaks, kinds of space and emphasis markers may differ between a quote and its page; the
     * words may not.
     */
    public static String normalise(String text) {
        String unmarked =
                EMPHASIS.matcher(ModelText.withoutControlCharacters(text)).replaceAll("");
        return WHITESPACE.matcher(unmarked).replaceAll(" ").strip();
    }
}
