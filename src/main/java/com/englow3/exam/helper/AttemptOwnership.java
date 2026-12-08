package com.englow3.exam.helper;

import java.util.Optional;
import java.util.UUID;

import com.englow3.exam.entity.ExamAttempt;
import com.englow3.shared.error.NotFoundException;

public final class AttemptOwnership {

    private AttemptOwnership() {
    }

    public static ExamAttempt requireOwned(Optional<ExamAttempt> candidate, UUID userId, UUID attemptId) {
        return candidate.filter(attempt -> attempt.getUserId().equals(userId)).orElseThrow(
                () -> new NotFoundException("ATTEMPT_NOT_FOUND", "No exam attempt with id %s".formatted(attemptId)));
    }
}
