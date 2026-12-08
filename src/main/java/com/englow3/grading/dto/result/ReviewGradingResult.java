package com.englow3.grading.dto.result;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record ReviewGradingResult(UUID id, UUID answerId, UUID submittedBy, String skill, int revision, String status,
        String promptSnapshot, String answerText, String audioUrl, String report, String transcript, BigDecimal overall,
        UUID assignedTo, UUID reviewerId, String note, Instant createdAt, Instant gradedAt) {
}
