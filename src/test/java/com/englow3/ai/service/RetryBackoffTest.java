package com.englow3.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class RetryBackoffTest {

    @Test
    void onlyARateLimitHasAWaitFloor() {
        assertThat(RetryBackoff.floorFor("AI_PROVIDER_HTTP_429")).isEqualTo(Duration.ofMinutes(1));
        assertThat(RetryBackoff.floorFor("AI_PROVIDER_HTTP_503")).isEqualTo(Duration.ZERO);
        assertThat(RetryBackoff.floorFor(null)).isEqualTo(Duration.ZERO);
    }

    @Test
    void waitsTheFirstDelayAfterTheFirstFailure() {
        assertThat(RetryBackoff.delayAfter(0)).isEqualTo(RetryBackoff.FIRST_DELAY);
    }

    @Test
    void doublesWithEachFailure() {
        assertThat(RetryBackoff.delayAfter(1)).isEqualTo(RetryBackoff.FIRST_DELAY.multipliedBy(2));
        assertThat(RetryBackoff.delayAfter(2)).isEqualTo(RetryBackoff.FIRST_DELAY.multipliedBy(4));
    }

    /** Unbounded doubling puts the eleventh attempt next week, by which time nobody is waiting for it. */
    @Test
    void stopsGrowingAtTheCeiling() {
        assertThat(RetryBackoff.delayAfter(20)).isEqualTo(RetryBackoff.MAX_DELAY);
    }

    /** Nothing writes a negative count, but a shift by a negative number is worse than clamping. */
    @Test
    void treatsANonsenseCountAsTheFirstFailure() {
        assertThat(RetryBackoff.delayAfter(-3)).isEqualTo(RetryBackoff.FIRST_DELAY);
    }

    /** A row carrying an absurd retry count must not overflow the shift into a tiny delay. */
    @Test
    void staysAtTheCeilingForAnAbsurdCount() {
        assertThat(RetryBackoff.delayAfter(Integer.MAX_VALUE)).isEqualTo(RetryBackoff.MAX_DELAY);
    }
}
