package com.englow3.exam.api;

import java.util.UUID;

public record ExamSittingScored(UUID attemptId, UUID userId, UUID examId, boolean fullMode) {
}
