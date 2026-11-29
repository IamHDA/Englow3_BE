package com.englow3.grading.entity;

import java.time.Instant;
import java.util.UUID;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;

/**
 * A grading handed to one reviewer. It stays active until it is ended, and a grading has at most one active assignment;
 * moving it ends the old row and adds a new one so the history of who held it is kept.
 */
@Entity
@Table(name = "answer_review_assignments")
@Getter
public class AnswerReviewAssignment extends BasePersistedEntity {
    private static final int MAX_NOTE_LENGTH = 2000;

    private UUID gradingId;
    private UUID reviewerId;
    private UUID assignedBy;
    private String note;
    private Instant createdAt;
    private Instant endedAt;

    protected AnswerReviewAssignment() {
    }

    /** Only a grading waiting for a person, or one the AI gave up on, can be handed to a reviewer. */
    public static AnswerReviewAssignment assign(AnswerGrading grading, UUID reviewerId, UUID assignedBy, String note,
            Instant now) {
        if (grading.getStatus() != AnswerGradingStatus.NEEDS_REVIEW
                && grading.getStatus() != AnswerGradingStatus.FAILED) {
            throw new ConflictException("GRADING_NOT_ASSIGNABLE",
                    "Only a grading waiting for a person can be assigned, and it is " + grading.getStatus());
        }
        if (reviewerId.equals(grading.getSubmittedBy())) {
            throw new ForbiddenException("REVIEW_OWN_SUBMISSION", "A learner cannot review their own submission");
        }
        if (note == null || note.isBlank() || note.strip().length() > MAX_NOTE_LENGTH) {
            throw new BadRequestException("ASSIGNMENT_NOTE_REQUIRED",
                    "Explain the assignment in at most " + MAX_NOTE_LENGTH + " characters");
        }
        AnswerReviewAssignment assignment = new AnswerReviewAssignment();
        assignment.id = UUID.randomUUID();
        assignment.gradingId = grading.getId();
        assignment.reviewerId = reviewerId;
        assignment.assignedBy = assignedBy;
        assignment.note = note.strip();
        assignment.createdAt = now;
        return assignment;
    }

    public void end(Instant now) {
        if (endedAt != null) {
            throw new ConflictException("ASSIGNMENT_ENDED", "The assignment has already ended");
        }
        endedAt = now;
    }
}
