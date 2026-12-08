package com.englow3.exam.dto.result;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.entity.AnswerGradingStatus;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.ExamAttemptMode;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.SectionType;

public record SectionSittingResult(UUID attemptId, UUID examId, String title, ExamAttemptStatus status,
        boolean sectioned, ExamAttemptMode mode, Integer timeLimitSeconds, Instant deadlineAt,
        Instant gradingDeadlineAt, long draftVersion, List<SubmittedAnswer> draftAnswers, List<SectionState> sections,
        List<AnswerResult> answers, BigDecimal overallBand, boolean estimated) {

    public record SectionState(UUID id, SectionType type, AttemptSectionStatus status, Instant startedAt,
            Instant expiresAt, Instant submittedAt, BigDecimal rawScore, BigDecimal maxRawScore, BigDecimal band,
            int questionCount) {
    }

    public record AnswerResult(UUID questionId, AnswerGradingStatus gradingStatus, String textAnswer, String audioUrl,
            String report, BigDecimal rawScore) {
    }
}
