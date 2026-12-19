package com.englow3.ai.api;

import java.util.UUID;
import java.time.Duration;

import com.englow3.ai.client.LlmException;
import com.englow3.ai.client.SpeechAssessmentException;

public interface AiJobHandler {

    String jobType();

    Outcome run(UUID jobId, UUID targetId, String inputPayload);

    default void onSucceeded(UUID targetId, String inputPayload, String outputPayload) {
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

        /** A provider failure keeps its retry advice; each case gets the handler's own message. */
        public static Outcome from(LlmException e, String unavailableMessage, String rejectedMessage) {
            return providerFailure(e.getCode(), e.isRetryable(), e.getRetryAfter(), unavailableMessage,
                    rejectedMessage);
        }

        public static Outcome from(SpeechAssessmentException e, String unavailableMessage, String rejectedMessage) {
            return providerFailure(e.getCode(), e.isRetryable(), e.getRetryAfter(), unavailableMessage,
                    rejectedMessage);
        }

        private static Outcome providerFailure(String code, boolean retryable, Duration retryAfter,
                String unavailableMessage, String rejectedMessage) {
            return retryable ? transientFailure(code, unavailableMessage).retryAfter(retryAfter)
                    : permanentFailure(code, rejectedMessage);
        }
    }
}
