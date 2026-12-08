package com.englow3.shared.ratelimit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com.englow3.shared.error.TooManyRequestsException;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class UserRateLimiter {

    private static final int MAX_TRACKED = 50_000;

    private final Clock clock;

    private record Window(Instant start, int used) {
    }

    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    public void check(UUID userId, String action, int max, Duration window) {
        // ------------- [1]. Keep memory bounded: drop expired windows, or all of them if still full -------------
        Instant now = clock.instant();
        if (windows.size() >= MAX_TRACKED) {
            windows.entrySet().removeIf(entry -> !entry.getValue().start().plus(window).isAfter(now));
            if (windows.size() >= MAX_TRACKED) {
                windows.clear();
            }
        }
        // ------------- [2]. Count this request in the user's current window, opening a new one if it expired
        // -------------
        Window result = windows.compute(userId + ":" + action, (key, current) -> {
            if (current == null || !current.start().plus(window).isAfter(now)) {
                return new Window(now, 1);
            }
            return new Window(current.start(), current.used() + 1);
        });
        // ------------- [3]. Over the limit -------------
        if (result.used() > max) {
            throw new TooManyRequestsException("RATE_LIMITED", "Too many requests. Please try again in a few minutes");
        }
    }
}
