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

class AnswerGradingTest {
    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    private static final BigDecimal SIX_AND_A_HALF = new BigDecimal("6.5");

    private final UUID learner = UUID.randomUUID();
    private final UUID author = UUID.randomUUID();
    private final UUID reviewer = UUID.randomUUID();

    private AnswerGrading queued() {
        return AnswerGrading.request(UUID.randomUUID(), learner, author, GradingSkill.WRITING,
                "{\"title\":\"Opinion\"}", "My essay", null, NOW);
    }

    private AnswerGrading needsReview() {
        AnswerGrading grading = queued();
        grading.sendToReview();
        return grading;
    }

    private AnswerGrading completed() {
        AnswerGrading grading = queued();
        grading.completeByAi("{\"overall\":6.5}", SIX_AND_A_HALF, "heard", NOW);
        return grading;
    }

    private static String codeOf(Throwable thrown) {
        return ((DomainException) thrown).getCode();
    }

    @Test
    void aRequestedWritingWaitsForTheAi() {
        UUID answer = UUID.randomUUID();

        AnswerGrading grading = AnswerGrading.request(answer, learner, author, GradingSkill.WRITING,
                "{\"title\":\"Opinion\"}", "My essay", null, NOW);

        assertThat(grading.getId()).isNotNull();
        assertThat(grading.getAnswerId()).isEqualTo(answer);
        assertThat(grading.getSubmittedBy()).isEqualTo(learner);
        assertThat(grading.getPromptAuthorId()).isEqualTo(author);
        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.QUEUED);
        assertThat(grading.getRevision()).isEqualTo(1);
        assertThat(grading.getAnswerText()).isEqualTo("My essay");
        assertThat(grading.getPromptSnapshot()).isEqualTo("{\"title\":\"Opinion\"}");
        assertThat(grading.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void thePromptAuthorMayBeUnknown() {
        AnswerGrading grading = AnswerGrading.request(UUID.randomUUID(), learner, null, GradingSkill.WRITING, "{}",
                "My essay", null, NOW);

        assertThat(grading.getPromptAuthorId()).isNull();
    }

    @Test
    void aRequestedSpeakingCarriesItsRecording() {
        AnswerGrading grading = AnswerGrading.request(UUID.randomUUID(), learner, author, GradingSkill.SPEAKING, "{}",
                null, "recordings/a.wav", NOW);

        assertThat(grading.getAudioObjectKey()).isEqualTo("recordings/a.wav");
        assertThat(grading.getAnswerText()).isNull();
    }

    @Test
    void writingCarriesNoRecording() {
        assertThatThrownBy(() -> AnswerGrading.request(UUID.randomUUID(), learner, author, GradingSkill.WRITING, "{}",
                "text", "a.wav", NOW)).isInstanceOf(BadRequestException.class)
                        .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("GRADING_REQUEST_INVALID"));
    }

    @Test
    void aWritingAnswerMustHaveSomethingToMark() {
        for (String empty : new String[] { null, "", "  \n " }) {
            assertThatThrownBy(() -> AnswerGrading.request(UUID.randomUUID(), learner, author, GradingSkill.WRITING,
                    "{}", empty, null, NOW)).isInstanceOf(BadRequestException.class)
                            .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("GRADING_ANSWER_EMPTY"));
        }
    }

    @Test
    void speakingCarriesARecordingAndNoText() {
        assertThatThrownBy(() -> AnswerGrading.request(UUID.randomUUID(), learner, author, GradingSkill.SPEAKING, "{}",
                null, null, NOW)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> AnswerGrading.request(UUID.randomUUID(), learner, author, GradingSkill.SPEAKING, "{}",
                "text", "a.wav", NOW)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void aGradingNeedsThePromptItIsMarkedAgainst() {
        assertThatThrownBy(() -> AnswerGrading.request(UUID.randomUUID(), learner, author, GradingSkill.WRITING, " ",
                "text", null, NOW)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void anAiResultCompletesAQueuedGrading() {
        AnswerGrading grading = queued();

        boolean recorded = grading.completeByAi("{\"overall\":6.5}", SIX_AND_A_HALF, "heard", NOW.plusSeconds(60));

        assertThat(recorded).isTrue();
        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.COMPLETED);
        assertThat(grading.getOverall()).isEqualByComparingTo(SIX_AND_A_HALF);
        assertThat(grading.getReport()).isEqualTo("{\"overall\":6.5}");
        assertThat(grading.getTranscript()).isEqualTo("heard");
        assertThat(grading.getGradedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(grading.getReviewerId()).isNull();
    }

    @Test
    void anAiDraftLeavesTheGradingWaitingForAPerson() {
        AnswerGrading grading = queued();

        boolean recorded = grading.draftByAi("{\"overall\":6.5}", SIX_AND_A_HALF, "heard", NOW.plusSeconds(60));

        assertThat(recorded).isTrue();
        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
        assertThat(grading.getAiOverall()).isEqualByComparingTo(SIX_AND_A_HALF);
        assertThat(grading.getAiReport()).isEqualTo("{\"overall\":6.5}");
        assertThat(grading.getAiTranscript()).isEqualTo("heard");
        assertThat(grading.getAiDraftedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(grading.getReport()).isNull();
        assertThat(grading.getOverall()).isNull();
        assertThat(grading.getGradedAt()).isNull();
        assertThat(grading.getReviewerId()).isNull();
    }

    @Test
    void aTeacherConfirmingAnAiDraftKeepsTheDraftForComparison() {
        AnswerGrading grading = queued();
        grading.draftByAi("{\"overall\":6.5}", SIX_AND_A_HALF, "heard", NOW);

        grading.completeByReviewer(reviewer, "{\"overall\":7}", new BigDecimal("7"), "heard", "Agree, slightly higher",
                NOW.plusSeconds(60));

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.COMPLETED);
        assertThat(grading.getOverall()).isEqualByComparingTo("7");
        assertThat(grading.getReviewerId()).isEqualTo(reviewer);
        assertThat(grading.getAiOverall()).isEqualByComparingTo(SIX_AND_A_HALF);
    }

    @Test
    void anAiDraftIsIgnoredOnceTheGradingIsCompleted() {
        AnswerGrading grading = completed();

        assertThat(grading.draftByAi("{}", new BigDecimal("9"), null, NOW)).isFalse();

        assertThat(grading.getAiReport()).isNull();
        assertThat(grading.getAiOverall()).isNull();
    }

    @Test
    void aGradingWaitingForAPersonTakesOneAiDraftAskedForByThatPerson() {
        AnswerGrading grading = needsReview();
        grading.requireAiDraftable();

        assertThat(grading.draftByAi("{\"overall\":6.5}", SIX_AND_A_HALF, "heard", NOW)).isTrue();

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
        assertThat(grading.getAiOverall()).isEqualByComparingTo(SIX_AND_A_HALF);
        assertThat(grading.draftByAi("{\"overall\":9}", new BigDecimal("9"), null, NOW)).isFalse();
        assertThat(grading.getAiOverall()).isEqualByComparingTo(SIX_AND_A_HALF);
        assertThatThrownBy(grading::requireAiDraftable)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("AI_DRAFT_EXISTS"));
    }

    @Test
    void anAiDraftCanOnlyBeAskedForWhileTheGradingWaitsForAPerson() {
        assertThatThrownBy(completed()::requireAiDraftable)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("CONTENT_CHANGED"));
        assertThatThrownBy(queued()::requireAiDraftable)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("CONTENT_CHANGED"));
    }

    @Test
    void aRepeatedAiResultChangesNothing() {
        AnswerGrading grading = completed();

        boolean recorded = grading.completeByAi("{\"overall\":9}", new BigDecimal("9"), "other", NOW.plusSeconds(60));

        assertThat(recorded).isFalse();
        assertThat(grading.getReport()).isEqualTo("{\"overall\":6.5}");
        assertThat(grading.getOverall()).isEqualByComparingTo(SIX_AND_A_HALF);
        assertThat(grading.getGradedAt()).isEqualTo(NOW);
    }

    @Test
    void anAiResultIsIgnoredOnceTheGradingMovedToAPerson() {
        AnswerGrading grading = needsReview();

        assertThat(grading.completeByAi("{}", SIX_AND_A_HALF, null, NOW)).isFalse();

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
    }

    @Test
    void theAiGivingUpSendsAWaitingGradingToAPerson() {
        AnswerGrading grading = queued();

        grading.fail();

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
    }

    @Test
    void aRepeatedGiveUpChangesNothing() {
        AnswerGrading grading = queued();
        grading.fail();

        grading.fail();

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
    }

    @Test
    void aCompletedGradingIsNotChangedByALateGiveUp() {
        AnswerGrading grading = completed();

        grading.fail();

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.COMPLETED);
    }

    @Test
    void aQueuedGradingCanGoToAPerson() {
        AnswerGrading grading = queued();

        grading.sendToReview();

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
    }

    @Test
    void aCompletedGradingCannotGoBackToAPerson() {
        assertThatThrownBy(() -> completed().sendToReview()).isInstanceOf(ConflictException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("GRADING_STATE_INVALID"));
    }

    @Test
    void aReviewerCompletesAGradingWaitingForAPerson() {
        AnswerGrading grading = needsReview();

        grading.completeByReviewer(reviewer, "{\"overall\":6.5}", SIX_AND_A_HALF, "heard", "  Reasoned.  ",
                NOW.plusSeconds(60));

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.COMPLETED);
        assertThat(grading.getReviewerId()).isEqualTo(reviewer);
        assertThat(grading.getNote()).isEqualTo("Reasoned.");
        assertThat(grading.getOverall()).isEqualByComparingTo(SIX_AND_A_HALF);
        assertThat(grading.getTranscript()).isEqualTo("heard");
        assertThat(grading.getGradedAt()).isEqualTo(NOW.plusSeconds(60));
    }

    @Test
    void aReviewerCannotMarkAGradingTheAiIsStillWorkingOn() {
        AnswerGrading grading = queued();

        assertThatThrownBy(() -> grading.completeByReviewer(reviewer, "{}", SIX_AND_A_HALF, null, "note", NOW))
                .isInstanceOf(ConflictException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("GRADING_NOT_REVIEWABLE"));
        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.QUEUED);
    }

    @Test
    void aReviewerCannotMarkTheirOwnSubmission() {
        AnswerGrading grading = needsReview();

        assertThatThrownBy(() -> grading.completeByReviewer(learner, "{}", SIX_AND_A_HALF, null, "note", NOW))
                .isInstanceOf(ForbiddenException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("ACCESS_DENIED"));
        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
    }

    @Test
    void aReviewerMustExplainTheMarking() {
        AnswerGrading grading = needsReview();

        assertThatThrownBy(() -> grading.completeByReviewer(reviewer, "{}", SIX_AND_A_HALF, null, " ", NOW))
                .isInstanceOf(BadRequestException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("REVIEW_NOTE_REQUIRED"));
        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
    }

    @Test
    void aCorrectionIsANewRowWithTheNextRevision() {
        AnswerGrading original = AnswerGrading.request(UUID.randomUUID(), learner, author, GradingSkill.SPEAKING,
                "{\"title\":\"Talk\"}", null, "a.wav", NOW);
        original.completeByAi("{\"overall\":6.5}", SIX_AND_A_HALF, "heard", NOW);

        AnswerGrading correction = original.correct(reviewer, "{\"overall\":7}", new BigDecimal("7"), " Too harsh. ",
                NOW.plusSeconds(60));

        assertThat(correction.getId()).isNotEqualTo(original.getId());
        assertThat(correction.getAnswerId()).isEqualTo(original.getAnswerId());
        assertThat(correction.getRevision()).isEqualTo(2);
        assertThat(correction.getStatus()).isEqualTo(AnswerGradingStatus.COMPLETED);
        assertThat(correction.getOverall()).isEqualByComparingTo("7");
        assertThat(correction.getReport()).isEqualTo("{\"overall\":7}");
        assertThat(correction.getReviewerId()).isEqualTo(reviewer);
        assertThat(correction.getNote()).isEqualTo("Too harsh.");
        assertThat(correction.getGradedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(correction.getSubmittedBy()).isEqualTo(learner);
        assertThat(correction.getPromptAuthorId()).isEqualTo(author);
        assertThat(correction.getPromptSnapshot()).isEqualTo("{\"title\":\"Talk\"}");
        assertThat(correction.getAudioObjectKey()).isEqualTo("a.wav");
        assertThat(correction.getTranscript()).isEqualTo("heard");
    }

    @Test
    void aCorrectionLeavesTheReplacedRowAsItWas() {
        AnswerGrading original = completed();

        original.correct(reviewer, "{\"overall\":7}", new BigDecimal("7"), "Too harsh.", NOW.plusSeconds(60));

        assertThat(original.getRevision()).isEqualTo(1);
        assertThat(original.getReport()).isEqualTo("{\"overall\":6.5}");
        assertThat(original.getOverall()).isEqualByComparingTo(SIX_AND_A_HALF);
        assertThat(original.getReviewerId()).isNull();
        assertThat(original.getGradedAt()).isEqualTo(NOW);
    }

    @Test
    void onlyACompletedGradingCanBeCorrected() {
        assertThatThrownBy(() -> queued().correct(reviewer, "{}", SIX_AND_A_HALF, "note", NOW))
                .isInstanceOf(ConflictException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("GRADING_NOT_CORRECTABLE"));
    }

    @Test
    void anAdministratorCannotCorrectTheirOwnSubmission() {
        assertThatThrownBy(() -> completed().correct(learner, "{}", SIX_AND_A_HALF, "note", NOW))
                .isInstanceOf(ForbiddenException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("ACCESS_DENIED"));
    }

    @Test
    void aCorrectionMustBeExplained() {
        assertThatThrownBy(() -> completed().correct(reviewer, "{}", SIX_AND_A_HALF, null, NOW))
                .isInstanceOf(BadRequestException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("REVIEW_NOTE_REQUIRED"));
    }

    @Test
    void refusesAnActionTakenOnAnOlderRevision() {
        AnswerGrading grading = needsReview();
        grading.requireRevision(1);

        assertThatThrownBy(() -> grading.requireRevision(2)).isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("code", "CONTENT_CHANGED");
    }

    @Test
    void isAssignedOnlyWhileWaitingForAPersonAtTheSeenRevision() {
        needsReview().requireAssignableAt(1);

        assertThatThrownBy(() -> queued().requireAssignableAt(1)).hasFieldOrPropertyWithValue("code",
                "CONTENT_CHANGED");
        assertThatThrownBy(() -> needsReview().requireAssignableAt(2)).hasFieldOrPropertyWithValue("code",
                "CONTENT_CHANGED");
    }
}
