package com.englow3.ai.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import com.englow3.ai.api.AiJobHandler.Outcome;
import com.englow3.ai.client.LlmException;

class OutcomeTest {

    @Test
    void aRetryableProviderFailureIsTransientAndKeepsItsDelay() {
        LlmException busy = new LlmException("LLM_BUSY", "busy", true).retryAfter("30");

        Outcome outcome = Outcome.from(busy, "unavailable", "rejected");

        assertThat(outcome.retryable()).isTrue();
        assertThat(outcome.errorCode()).isEqualTo("LLM_BUSY");
        assertThat(outcome.errorMessage()).isEqualTo("unavailable");
        assertThat(outcome.retryAfter()).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void aRejectedRequestFailsForGood() {
        Outcome outcome = Outcome.from(new LlmException("LLM_REJECTED", "no", false), "unavailable", "rejected");

        assertThat(outcome.retryable()).isFalse();
        assertThat(outcome.errorMessage()).isEqualTo("rejected");
        assertThat(outcome.retryAfter()).isNull();
    }
}
