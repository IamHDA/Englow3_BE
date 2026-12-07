package com.englow3.exam.helper;

import java.util.Optional;
import java.util.UUID;

import com.englow3.exam.entity.ExamAttempt;
import com.englow3.shared.error.NotFoundException;

/**
 * Who may reach an attempt. Pure: the caller loads the attempt (plain or locked, as its use case needs) and says who is
 * asking.
 */
public final class AttemptOwnership {

    private AttemptOwnership() {
    }

    /**
     * The attempt, if it exists and belongs to {@code userId}. Someone else's attempt answers exactly like a missing
     * one, so an id never reveals whose attempt it is.
     *
     * @throws NotFoundException
     *             ATTEMPT_NOT_FOUND when there is no attempt, or it is another user's
     */
    public static ExamAttempt requireOwned(Optional<ExamAttempt> candidate, UUID userId, UUID attemptId) {
        return candidate.filter(attempt -> attempt.getUserId().equals(userId)).orElseThrow(
                () -> new NotFoundException("ATTEMPT_NOT_FOUND", "No exam attempt with id %s".formatted(attemptId)));
    }
}
