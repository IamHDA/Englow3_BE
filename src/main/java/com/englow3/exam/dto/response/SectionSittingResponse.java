package com.englow3.exam.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

import com.englow3.exam.dto.result.SectionSittingResult;
import com.englow3.exam.entity.AnswerGradingStatus;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.ExamAttemptMode;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.SectionType;

/** The shape the section screen of web and mobile reads; see {@link SectionSittingResult}. */
public record SectionSittingResponse(UUID attemptId, UUID examId, String title, ExamAttemptStatus status,
        boolean sectioned, ExamAttemptMode mode, @Schema(nullable = true) Integer timeLimitSeconds, Instant deadlineAt,
        Instant gradingDeadlineAt, long draftVersion, List<DraftAnswer> draftAnswers, List<SectionState> sections,
        List<AnswerResult> answers, BigDecimal overallBand, boolean estimated) {

    public record DraftAnswer(UUID questionId, List<UUID> selectedOptionIds, String textAnswer, UUID audioUploadId) {
    }

    public record SectionState(UUID id, SectionType type, AttemptSectionStatus status, Instant startedAt,
            Instant expiresAt, Instant submittedAt, BigDecimal rawScore, BigDecimal maxRawScore, BigDecimal band,
            int questionCount) {
    }

    public record AnswerResult(UUID questionId, AnswerGradingStatus gradingStatus, String textAnswer, String audioUrl,
            String report, BigDecimal rawScore) {
    }

    public static SectionSittingResponse from(SectionSittingResult result) {
        return new SectionSittingResponse(result.attemptId(), result.examId(), result.title(), result.status(),
                result.sectioned(), result.mode(), result.timeLimitSeconds(), result.deadlineAt(),
                result.gradingDeadlineAt(), result.draftVersion(),
                result.draftAnswers().stream()
                        .map(answer -> new DraftAnswer(answer.questionId(), answer.selectedOptionIds(),
                                answer.textAnswer(), answer.audioUploadId()))
                        .toList(),
                result.sections().stream()
                        .map(section -> new SectionState(section.id(), section.type(), section.status(),
                                section.startedAt(), section.expiresAt(), section.submittedAt(), section.rawScore(),
                                section.maxRawScore(), section.band(), section.questionCount()))
                        .toList(),
                result.answers().stream()
                        .map(answer -> new AnswerResult(answer.questionId(), answer.gradingStatus(),
                                answer.textAnswer(), answer.audioUrl(), answer.report(), answer.rawScore()))
                        .toList(),
                result.overallBand(), result.estimated());
    }
}
