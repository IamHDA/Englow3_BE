package com.englow3.quiz.dto.result;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.englow3.quiz.entity.QuizAttempt;

/** A compact, owner-scoped history row. Review content is loaded only by the attempt result endpoint. */
public record QuizAttemptHistoryResult(UUID id, UUID quizId, Instant startedAt, Instant submittedAt,
        BigDecimal scorePercentage, int correctAnswerCount, int questionCount, boolean passed) {

    public static QuizAttemptHistoryResult from(QuizAttempt attempt) {
        return new QuizAttemptHistoryResult(attempt.getId(), attempt.getQuizId(), attempt.getStartedAt(),
                attempt.getSubmittedAt(), attempt.getScorePercentage(), attempt.getCorrectAnswerCount(),
                attempt.getQuestionCount(), Boolean.TRUE.equals(attempt.getPassed()));
    }
}
