package com.englow3.ai.service;

import java.time.Duration;

public final class RetryBackoff {

    static final Duration FIRST_DELAY = Duration.ofSeconds(5);
    static final Duration MAX_DELAY = Duration.ofMinutes(10);

    /**
     * A provider that refused for its rate limit counts tokens per minute: retrying within that minute is refused again
     * and spends an attempt for nothing, so a rate-limited job waits the whole window.
     */
    static final Duration RATE_LIMIT_WINDOW = Duration.ofMinutes(1);
    static final String RATE_LIMITED = "AI_PROVIDER_HTTP_429";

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

    /** The shortest wait before retrying a failure with this code; zero when the usual backoff is enough. */
    public static Duration floorFor(String errorCode) {
        return RATE_LIMITED.equals(errorCode) ? RATE_LIMIT_WINDOW : Duration.ZERO;
    }
}
