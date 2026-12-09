package com.coreeng.supportbot.slack;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class SlackTimestampsTest {
    @Test
    void keepsMicroseconds() {
        assertThat(SlackTimestamps.toInstant("978948000.123456"))
                .isEqualTo(Instant.ofEpochSecond(978948000, 123_456_000));
    }

    @Test
    void padsShortFractions() {
        assertThat(SlackTimestamps.toInstant("978948000.5")).isEqualTo(Instant.ofEpochSecond(978948000, 500_000_000));
    }

    @Test
    void acceptsWholeSeconds() {
        assertThat(SlackTimestamps.toInstant("978948000")).isEqualTo(Instant.ofEpochSecond(978948000));
    }
}
