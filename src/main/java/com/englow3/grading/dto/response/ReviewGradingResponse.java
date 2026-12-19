package com.englow3.grading.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.englow3.grading.dto.result.ReviewGradingResult;

public record ReviewGradingResponse(UUID id, UUID answerId, UUID submittedBy, String skill, int revision, String status,
        String promptSnapshot, String answerText, String audioUrl, String report, String transcript, BigDecimal overall,
        UUID assignedTo, UUID reviewerId, String note, Instant createdAt, Instant gradedAt,
        ReviewGradingResult.AiDraft aiDraft) {

    public static ReviewGradingResponse from(ReviewGradingResult result) {
        return new ReviewGradingResponse(result.id(), result.answerId(), result.submittedBy(), result.skill(),
                result.revision(), result.status(), result.promptSnapshot(), result.answerText(), result.audioUrl(),
                result.report(), result.transcript(), result.overall(), result.assignedTo(), result.reviewerId(),
                result.note(), result.createdAt(), result.gradedAt(), result.aiDraft());
    }
}
