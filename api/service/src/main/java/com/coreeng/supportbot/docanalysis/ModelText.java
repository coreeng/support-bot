package com.coreeng.supportbot.docanalysis;

import java.util.regex.Pattern;

/** What text written by a model goes through before it is checked or stored. */
final class ModelText {

    // Postgres refuses NUL in text, and no stored field has a use for the rest. Whitespace stays: it
    // separates words until it is collapsed.
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}&&[^\\s\\u0085]]");
    private static final String ELLIPSIS = "…";

    private ModelText() {}

    static String withoutControlCharacters(String text) {
        return CONTROL.matcher(text).replaceAll("");
    }

    /** At most {@code maxLength} characters, ending in an ellipsis when the text was cut. */
    static String truncated(String text, int maxLength) {
        if (text.length() <= maxLength) {
            return text;
        }
        int end = maxLength - ELLIPSIS.length();
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end).stripTrailing() + ELLIPSIS;
    }
}
