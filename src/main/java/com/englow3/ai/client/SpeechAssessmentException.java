package com.englow3.ai.client;

import lombok.Getter;

@Getter
public class SpeechAssessmentException extends RuntimeException {

    private final String code;
    private final boolean retryable;
    private java.time.Duration retryAfter;

    public SpeechAssessmentException retryAfter(String seconds) {
        try {
            retryAfter = java.time.Duration.ofSeconds(Math.min(600, Math.max(1, Long.parseLong(seconds))));
        } catch (RuntimeException ignored) {
        }
        return this;
    }

    public SpeechAssessmentException(String code, String message, boolean retryable) {
        super(message);
        this.code = code;
        this.retryable = retryable;
    }
}
