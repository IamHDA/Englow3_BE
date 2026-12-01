package com.englow3.grading.api;

import com.englow3.ai.api.AiJobHandler.Outcome;

/** One provider implementation for new exam answers and legacy assessment delivery. No database writes. */
public interface ProductiveGradingEngine {
    Outcome assess(String inputPayload);
}
