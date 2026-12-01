package com.englow3.exam.dto.result;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;

public record SectionSittingResult(UUID attemptId, UUID examId, String title, String status, boolean sectioned,
        Instant deadlineAt, Instant gradingDeadlineAt, long draftVersion, List<SubmittedAnswer> draftAnswers,
        List<SectionState> sections, List<AnswerResult> answers, BigDecimal overallBand, boolean estimated) {
    public record SectionState(UUID id, String type, String status, Instant startedAt, Instant expiresAt,
            Instant submittedAt, BigDecimal rawScore, BigDecimal maxRawScore, BigDecimal band, int questionCount) {
    }

    public record AnswerResult(UUID questionId, String gradingStatus, String textAnswer, String audioUrl, String report,
            BigDecimal rawScore) {
    }
}
