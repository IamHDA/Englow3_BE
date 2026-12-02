package com.englow3.quiz.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.englow3.quiz.dto.result.QuizAttemptHistoryResult;

public record QuizAttemptHistoryResponse(UUID id, UUID quizId, Instant startedAt, Instant submittedAt,
        BigDecimal scorePercentage, int correctAnswerCount, int questionCount, boolean passed) {

    public static QuizAttemptHistoryResponse from(QuizAttemptHistoryResult result) {
        return new QuizAttemptHistoryResponse(result.id(), result.quizId(), result.startedAt(), result.submittedAt(),
                result.scorePercentage(), result.correctAnswerCount(), result.questionCount(), result.passed());
    }
}
