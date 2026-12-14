package com.paysim.shared.config;

import java.time.Clock;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ClockConfigurationTest {

    @Test
    void truncatesTimestampsToMicroseconds() {
        Clock clock = new ClockConfiguration().clock();

        Instant now = Instant.now(clock);

        assertThat(now.getNano() % 1_000).isZero();
    }

    @Test
    void keepsTheClockInUtc() {
        Clock clock = new ClockConfiguration().clock();

        assertThat(clock.getZone()).isEqualTo(java.time.ZoneOffset.UTC);
    }
}
