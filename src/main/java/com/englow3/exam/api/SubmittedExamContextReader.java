package com.englow3.exam.api;

import java.util.UUID;
import java.math.BigDecimal;

public interface SubmittedExamContextReader {
    Question read(UUID attemptId, UUID questionId);

    record Question(UUID attemptId, UUID questionId, String prompt, String passage, String instructions,
            String selectedAnswers, String correctAnswers, String explanation, boolean correct,
            BigDecimal awardedRawScore, BigDecimal maxRawScore, boolean audioNotIncluded, boolean imageNotIncluded) {
    }
}
