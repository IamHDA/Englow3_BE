package com.englow3.tutor.dto.result;

import java.time.Instant;
import java.util.List;

public record TutorUsageResult(boolean enabled, int limit, int used, int remaining, Instant resetsAt,
        int maxMessageLength, boolean streaming, boolean voice, List<String> allowedModes,
        List<String> supportedContexts, boolean memorySupported) {
}
