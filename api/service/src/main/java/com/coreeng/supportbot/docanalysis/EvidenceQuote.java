package com.coreeng.supportbot.docanalysis;

import java.util.regex.Pattern;

/** The forms in which a quoted passage is compared with its page and stored. */
public final class EvidenceQuote {

    /**
     * Of the normalised quote. A shorter one, such as a single word, is found in almost any page, so
     * it would prove nothing.
     */
    public static final int MIN_LENGTH = 20;

    /** Of the normalised quote. */
    public static final int MAX_LENGTH = 200;

    static final int MAX_STORED_LENGTH = 400;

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

    /**
     * The quote as people read it: its emphasis markers stay, since removing them would also turn
     * {@code target_input_tokens} into {@code targetinputtokens}.
     */
    static String stored(String text) {
        String oneLine = WHITESPACE
                .matcher(ModelText.withoutControlCharacters(text))
                .replaceAll(" ")
                .strip();
        return ModelText.truncated(oneLine, MAX_STORED_LENGTH);
    }
}
