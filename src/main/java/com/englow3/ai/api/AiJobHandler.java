package com.englow3.ai.api;

import java.util.UUID;
import java.time.Duration;

public interface AiJobHandler {

    String handles();

    Outcome run(UUID jobId, UUID targetId, String inputPayload);

    default void complete(UUID targetId, String inputPayload, String outputPayload) {
    }

    default void onGaveUp(UUID targetId, String errorCode) {
    }

    default void onGaveUp(UUID targetId, String inputPayload, String errorCode) {
        onGaveUp(targetId, errorCode);
    }

    record Outcome(boolean success, String outputPayload, String errorCode, String errorMessage, boolean retryable,
            Duration retryAfter) {

        public Outcome(boolean success, String outputPayload, String errorCode, String errorMessage,
                boolean retryable) {
            this(success, outputPayload, errorCode, errorMessage, retryable, null);
        }

        public Outcome retryAfter(Duration delay) {
            return new Outcome(success, outputPayload, errorCode, errorMessage, retryable, delay);
        }

        public static Outcome succeeded(String outputPayload) {
            return new Outcome(true, outputPayload, null, null, false);
        }

        public static Outcome transientFailure(String errorCode, String errorMessage) {
            return new Outcome(false, null, errorCode, errorMessage, true);
        }

        public static Outcome permanentFailure(String errorCode, String errorMessage) {
            return new Outcome(false, null, errorCode, errorMessage, false);
        }
    }
}
