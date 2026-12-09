package com.englow3.user.api;

import java.math.BigDecimal;
import java.util.UUID;
import java.time.Instant;

public interface PlacementRecorder {
    void record(UUID userId, UUID attemptId, BigDecimal scorePercentage, Instant measuredAt);

    void recordLevelCheck(UUID userId, UUID examAttemptId, String level, Instant measuredAt);

    void recordIeltsBand(UUID userId, UUID examAttemptId, String level, BigDecimal band, Instant measuredAt,
            boolean finalResult);
}
