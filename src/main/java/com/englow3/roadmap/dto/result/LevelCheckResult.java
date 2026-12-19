package com.englow3.roadmap.dto.result;

import java.time.Instant;
import java.util.UUID;

import com.englow3.roadmap.entity.CefrLevel;

public record LevelCheckResult(UUID examAttemptId, UUID examId, String status, boolean speakingSkipped,
        CefrLevel vocabLevel, CefrLevel listeningLevel, CefrLevel speakingLevel, CefrLevel provisionalLevel,
        CefrLevel resultLevel, Instant startedAt, Instant scoredAt) {
}
