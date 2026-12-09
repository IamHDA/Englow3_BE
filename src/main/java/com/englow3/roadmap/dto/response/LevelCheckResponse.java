package com.englow3.roadmap.dto.response;

import java.time.Instant;
import java.util.UUID;

import com.englow3.roadmap.dto.result.LevelCheckResult;
import com.englow3.roadmap.entity.CefrLevel;

public record LevelCheckResponse(UUID examAttemptId, UUID examId, String status, boolean speakingSkipped,
        CefrLevel vocabLevel, CefrLevel listeningLevel, CefrLevel speakingLevel, CefrLevel provisionalLevel,
        CefrLevel resultLevel, Instant startedAt, Instant scoredAt) {

    public static LevelCheckResponse from(LevelCheckResult r) {
        return new LevelCheckResponse(r.examAttemptId(), r.examId(), r.status(), r.speakingSkipped(), r.vocabLevel(),
                r.listeningLevel(), r.speakingLevel(), r.provisionalLevel(), r.resultLevel(), r.startedAt(),
                r.scoredAt());
    }
}
