package com.englow3.grading.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.DomainException;
import com.englow3.shared.error.ForbiddenException;

class AnswerReviewAssignmentTest {
    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");

    private final UUID learner = UUID.randomUUID();
    private final UUID reviewer = UUID.randomUUID();
    private final UUID administrator = UUID.randomUUID();

    private AnswerGrading queued() {
        return AnswerGrading.request(UUID.randomUUID(), learner, UUID.randomUUID(), GradingSkill.WRITING, "{}",
                "My essay", null, NOW);
    }

    private AnswerGrading needsReview() {
        AnswerGrading grading = queued();
        grading.sendToReview();
        return grading;
    }

    private AnswerReviewAssignment assignment() {
        return AnswerReviewAssignment.assign(needsReview(), reviewer, administrator, "Has the rubric training", NOW);
    }

    private static String codeOf(Throwable thrown) {
        return ((DomainException) thrown).getCode();
    }

    @Test
    void anAssignmentIsActiveUntilItEnds() {
        AnswerGrading grading = needsReview();

        AnswerReviewAssignment assignment = AnswerReviewAssignment.assign(grading, reviewer, administrator,
                "  Has the rubric training  ", NOW);

        assertThat(assignment.getId()).isNotNull();
        assertThat(assignment.getGradingId()).isEqualTo(grading.getId());
        assertThat(assignment.getReviewerId()).isEqualTo(reviewer);
        assertThat(assignment.getAssignedBy()).isEqualTo(administrator);
        assertThat(assignment.getNote()).isEqualTo("Has the rubric training");
        assertThat(assignment.getCreatedAt()).isEqualTo(NOW);
        assertThat(assignment.getEndedAt()).isNull();
    }

    @Test
    void aGradingTheAiGaveUpOnCanBeAssigned() {
        AnswerGrading grading = queued();
        grading.fail("PROVIDER_DOWN");

        AnswerReviewAssignment assignment = AnswerReviewAssignment.assign(grading, reviewer, administrator, "note",
                NOW);

        assertThat(assignment.getGradingId()).isEqualTo(grading.getId());
    }

    @Test
    void aGradingTheAiIsStillWorkingOnCannotBeAssigned() {
        assertThatThrownBy(() -> AnswerReviewAssignment.assign(queued(), reviewer, administrator, "note", NOW))
                .isInstanceOf(ConflictException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("GRADING_NOT_ASSIGNABLE"));
    }

    @Test
    void aCompletedGradingCannotBeAssigned() {
        AnswerGrading grading = queued();
        grading.completeByAi("{}", new BigDecimal("6.5"), null, NOW);

        assertThatThrownBy(() -> AnswerReviewAssignment.assign(grading, reviewer, administrator, "note", NOW))
                .isInstanceOf(ConflictException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("GRADING_NOT_ASSIGNABLE"));
    }

    @Test
    void nobodyIsAssignedTheirOwnSubmission() {
        assertThatThrownBy(() -> AnswerReviewAssignment.assign(needsReview(), learner, administrator, "note", NOW))
                .isInstanceOf(ForbiddenException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("REVIEW_OWN_SUBMISSION"));
    }

    @Test
    void anAssignmentMustBeExplained() {
        for (String missing : new String[] { null, "", "  \n " }) {
            assertThatThrownBy(
                    () -> AnswerReviewAssignment.assign(needsReview(), reviewer, administrator, missing, NOW))
                            .isInstanceOf(BadRequestException.class)
                            .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("ASSIGNMENT_NOTE_REQUIRED"));
        }
    }

    @Test
    void anAssignmentNoteIsAtMost2000Characters() {
        assertThatThrownBy(
                () -> AnswerReviewAssignment.assign(needsReview(), reviewer, administrator, "x".repeat(2001), NOW))
                        .isInstanceOf(BadRequestException.class)
                        .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("ASSIGNMENT_NOTE_REQUIRED"));
        assertThat(
                AnswerReviewAssignment.assign(needsReview(), reviewer, administrator, "x".repeat(2000), NOW).getNote())
                        .hasSize(2000);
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

        assertThatThrownBy(() -> assignment.end(NOW.plusSeconds(120))).isInstanceOf(ConflictException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("ASSIGNMENT_ENDED"));
        assertThat(assignment.getEndedAt()).isEqualTo(NOW.plusSeconds(60));
    }
}
