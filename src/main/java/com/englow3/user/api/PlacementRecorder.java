package com.englow3.user.api;

import java.math.BigDecimal;
import java.util.UUID;

public interface PlacementRecorder {
    void record(UUID userId, UUID attemptId, BigDecimal scorePercentage, java.time.Instant measuredAt);

    void recordLevelCheck(UUID userId, UUID examAttemptId, String level, java.time.Instant measuredAt);

    void recordIeltsBand(UUID userId, UUID examAttemptId, String level, BigDecimal band, java.time.Instant measuredAt,
            boolean finalResult);
}
