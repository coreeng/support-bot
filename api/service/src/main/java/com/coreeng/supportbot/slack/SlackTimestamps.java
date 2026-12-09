package com.coreeng.supportbot.slack;

import java.time.Instant;

/** Converts Slack message and event timestamps, such as {@code 1700000000.123456}, to instants. */
public final class SlackTimestamps {
    private static final int MICROS_DIGITS = 6;

    private SlackTimestamps() {}

    /** The instant, to the microsecond, that a Slack timestamp names. */
    public static Instant toInstant(String ts) {
        String[] parts = ts.split("\\.", 2);
        long seconds = Long.parseLong(parts[0]);
        if (parts.length == 1 || parts[1].isEmpty()) {
            return Instant.ofEpochSecond(seconds);
        }
        String fraction = parts[1].length() > MICROS_DIGITS ? parts[1].substring(0, MICROS_DIGITS) : parts[1];
        String micros = (fraction + "000000").substring(0, MICROS_DIGITS);
        return Instant.ofEpochSecond(seconds, Long.parseLong(micros) * 1_000L);
    }
}
