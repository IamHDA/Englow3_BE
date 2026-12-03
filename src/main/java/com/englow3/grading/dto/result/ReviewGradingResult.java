package com.englow3.grading.dto.result;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One grading as the review queue shows it.
 *
 * @param promptSnapshot
 *            JSON text, as the learner saw the prompt
 * @param audioUrl
 *            presigned link to the recording, null for WRITING
 * @param report
 *            JSON text, null until COMPLETED
 * @param assignedTo
 *            the reviewer holding it now, null when nobody does
 * @param reviewerId
 *            who completed it, null until COMPLETED by a person
 */
public record ReviewGradingResult(UUID id, UUID answerId, UUID submittedBy, String skill, int revision, String status,
        String promptSnapshot, String answerText, String audioUrl, String report, String transcript, BigDecimal overall,
        UUID assignedTo, UUID reviewerId, String note, Instant createdAt, Instant gradedAt) {
}
