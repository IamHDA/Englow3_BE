package com.englow3.exam.entity;

import java.time.Instant;
import java.util.UUID;

import com.englow3.shared.error.BadRequestException;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.Getter;

/**
 * Who sent a paper for review and what the reviewer decided. Module-local like the other content modules' trails; the
 * one difference is the rejection code, {@code EXAM_REVIEW_NOTE_REQUIRED}, which is the exam module's own.
 */
@Embeddable
@Getter
public class ReviewTrail {

    @Column(name = "submitted_for_review_at")
    private Instant submittedForReviewAt;

    /** Who approved or turned the paper back. A plain UUID: {@code users} belongs to the user module. */
    @Column(name = "reviewed_by_user_id")
    private UUID reviewedByUserId;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    /** Why it was turned back. Cleared on approval: it described a paper that no longer exists. */
    @Column(name = "review_note")
    private String reviewNote;

    public void markSubmitted(Instant now) {
        submittedForReviewAt = now;
    }

    public void markApproved(UUID reviewerId, Instant now) {
        reviewedByUserId = reviewerId;
        reviewedAt = now;
        reviewNote = null;
    }

    /** Throws the exam module's own {@code EXAM_REVIEW_NOTE_REQUIRED} when the note is blank. */
    public void markRejected(UUID reviewerId, String note, Instant now) {
        if (note == null || note.isBlank()) {
            throw new BadRequestException("EXAM_REVIEW_NOTE_REQUIRED", "A rejection must say why");
        }
        reviewedByUserId = reviewerId;
        reviewedAt = now;
        reviewNote = note.strip();
    }
}
