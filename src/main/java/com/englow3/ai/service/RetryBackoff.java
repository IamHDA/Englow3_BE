package com.englow3.ai.service;

import java.time.Duration;

public final class RetryBackoff {

    static final Duration FIRST_DELAY = Duration.ofSeconds(5);
    static final Duration MAX_DELAY = Duration.ofMinutes(10);

    private RetryBackoff() {
    }

    public static Duration delayAfter(int retryCount) {
        if (retryCount <= 0) {
            return FIRST_DELAY;
        }
        long multiplier = 1L << Math.min(retryCount, 30);
        Duration delay = FIRST_DELAY.multipliedBy(multiplier);

        return delay.compareTo(MAX_DELAY) > 0 ? MAX_DELAY : delay;
    }
}
