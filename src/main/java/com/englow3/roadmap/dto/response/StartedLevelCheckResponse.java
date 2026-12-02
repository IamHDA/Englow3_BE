package com.englow3.roadmap.dto.response;

import java.util.UUID;

import com.englow3.roadmap.dto.result.StartedLevelCheckResult;

public record StartedLevelCheckResponse(UUID examAttemptId, UUID examId, boolean resumed) {

    public static StartedLevelCheckResponse from(StartedLevelCheckResult r) {
        return new StartedLevelCheckResponse(r.examAttemptId(), r.examId(), r.resumed());
    }
}
