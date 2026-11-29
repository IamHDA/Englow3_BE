package com.englow3.grading.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.DomainException;
import com.englow3.shared.error.ForbiddenException;

class AnswerReviewAssignmentTest {
    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");

    private final UUID grading = UUID.randomUUID();
    private final UUID learner = UUID.randomUUID();
    private final UUID reviewer = UUID.randomUUID();
    private final UUID administrator = UUID.randomUUID();

    private AnswerReviewAssignment assignment() {
        return AnswerReviewAssignment.assign(grading, learner, reviewer, administrator, "Has the rubric training", NOW);
    }

    @Test
    void anAssignmentIsActiveUntilItEnds() {
        AnswerReviewAssignment assignment = AnswerReviewAssignment.assign(grading, learner, reviewer, administrator,
                "  Has the rubric training  ", NOW);

        assertThat(assignment.getId()).isNotNull();
        assertThat(assignment.getGradingId()).isEqualTo(grading);
        assertThat(assignment.getReviewerId()).isEqualTo(reviewer);
        assertThat(assignment.getAssignedBy()).isEqualTo(administrator);
        assertThat(assignment.getNote()).isEqualTo("Has the rubric training");
        assertThat(assignment.getCreatedAt()).isEqualTo(NOW);
        assertThat(assignment.getEndedAt()).isNull();
    }

    @Test
    void nobodyIsAssignedTheirOwnSubmission() {
        assertThatThrownBy(() -> AnswerReviewAssignment.assign(grading, learner, learner, administrator, "note", NOW))
                .isInstanceOf(ForbiddenException.class).satisfies(
                        thrown -> assertThat(((DomainException) thrown).getCode()).isEqualTo("REVIEW_OWN_SUBMISSION"));
    }

    @Test
    void anAssignmentMustBeExplainedInAtMost2000Characters() {
        assertThatThrownBy(() -> AnswerReviewAssignment.assign(grading, learner, reviewer, administrator, " ", NOW))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(
                () -> AnswerReviewAssignment.assign(grading, learner, reviewer, administrator, "x".repeat(2001), NOW))
                        .isInstanceOf(BadRequestException.class);
        assertThat(AnswerReviewAssignment.assign(grading, learner, reviewer, administrator, "x".repeat(2000), NOW)
                .getNote()).hasSize(2000);
    }

    @Test
    void endingRecordsWhenTheAssignmentStopped() {
        AnswerReviewAssignment assignment = assignment();

        assignment.end(NOW.plusSeconds(60));

        assertThat(assignment.getEndedAt()).isEqualTo(NOW.plusSeconds(60));
    }

    @Test
    void anEndedAssignmentKeepsItsOriginalEndTime() {
        AnswerReviewAssignment assignment = assignment();
        assignment.end(NOW.plusSeconds(60));

        assertThatThrownBy(() -> assignment.end(NOW.plusSeconds(120))).isInstanceOf(ConflictException.class);
        assertThat(assignment.getEndedAt()).isEqualTo(NOW.plusSeconds(60));
    }
}
