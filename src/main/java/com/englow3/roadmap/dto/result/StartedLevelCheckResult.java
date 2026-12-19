package com.englow3.roadmap.dto.result;

import java.util.UUID;

public record StartedLevelCheckResult(UUID examAttemptId, UUID examId, boolean resumed) {
}
