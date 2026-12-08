package com.englow3.ai.client;

import lombok.Getter;
import java.time.Duration;

@Getter
public class LlmException extends RuntimeException {

    private final String code;
    private final boolean retryable;
    private Duration retryAfter;

    public LlmException retryAfter(String seconds) {
        try {
            retryAfter = Duration.ofSeconds(Math.min(600, Math.max(1, Long.parseLong(seconds))));
        } catch (RuntimeException ignored) {
        }
        return this;
    }

    public LlmException(String code, String message, boolean retryable) {
        super(message);
        this.code = code;
        this.retryable = retryable;
    }
}
