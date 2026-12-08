package com.englow3.exam.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ScoredExamAttemptReader {

    Optional<Sitting> read(UUID attemptId, UUID ownerId);

    Optional<Sitting> latestFullSitting(UUID examId, UUID ownerId, Instant since);

    Optional<Sitting> latestFull(UUID ownerId, String examType);

    List<UUID> examIdsOfFullSittings(UUID ownerId, String examType);

    List<SittingRef> scoredFullSince(String examType, Instant since, int page, int size);

    record SittingRef(UUID attemptId, UUID ownerId) {
    }

    record Sitting(UUID attemptId, UUID examId, String examType, String certificateType, String certificateVariant,
            boolean scored, boolean fullMode, BigDecimal scorePercentage, BigDecimal convertedScore, Instant scoredAt,
            List<SectionScore> sections, Instant startedAt, String status) {
    }

    record SectionScore(String sectionType, BigDecimal awarded, BigDecimal max, String status) {
    }
}
