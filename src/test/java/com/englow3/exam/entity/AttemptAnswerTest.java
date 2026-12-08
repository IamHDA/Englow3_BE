package com.englow3.exam.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/**
 * A graded paper saves one row per answer and one per selected option. If Spring Data cannot tell they are new it reads
 * each row first (a merge) before inserting it: two hundred answers cost hundreds of extra round trips, which on a
 * remote database was the half minute a full test took to submit.
 */
class AttemptAnswerTest {

    @Test
    void anAnswerJustGradedIsNewSoItIsInsertedWithoutBeingReadFirst() {
        AttemptAnswer answer = AttemptAnswer.graded(UUID.randomUUID(), UUID.randomUUID(), true, BigDecimal.ONE,
                Instant.now());

        assertThat(answer.isNew()).isTrue();
        assertThat(answer.getId()).isNotNull();
    }

    @Test
    void aSelectedOptionJustCreatedIsNew() {
        AttemptAnswerOption option = AttemptAnswerOption.selected(UUID.randomUUID(), UUID.randomUUID());

        assertThat(option.isNew()).isTrue();
        assertThat(option.getId()).isNotNull();
    }

    @Test
    void aWrittenAnswerWaitsForItsMarksWithNothingAwardedYet() {
        UUID attemptId = UUID.randomUUID(), questionId = UUID.randomUUID();
        Instant now = Instant.now();

        AttemptAnswer answer = AttemptAnswer.written(attemptId, questionId, "My essay", now);

        assertThat(answer.getGradingStatus()).isEqualTo(AnswerGradingStatus.AWAITING_GRADE);
        assertThat(answer.getExamAttemptId()).isEqualTo(attemptId);
        assertThat(answer.getQuestionId()).isEqualTo(questionId);
        assertThat(answer.getTextAnswer()).isEqualTo("My essay");
        assertThat(answer.getAudioObjectKey()).isNull();
        assertThat(answer.getAwardedRawScore()).isNull();
        assertThat(answer.getAnsweredAt()).isEqualTo(now);
        assertThat(answer.getGradedAt()).isNull();
        assertThat(answer.isNew()).isTrue();
        assertThat(answer.getId()).isNotNull();
    }

    @Test
    void aSpokenAnswerWaitsForItsMarksWithItsRecordingAndNoText() {
        AttemptAnswer answer = AttemptAnswer.spoken(UUID.randomUUID(), UUID.randomUUID(),
                "exam-recordings/a/q/answer.wav", Instant.now());

        assertThat(answer.getGradingStatus()).isEqualTo(AnswerGradingStatus.AWAITING_GRADE);
        assertThat(answer.getAudioObjectKey()).isEqualTo("exam-recordings/a/q/answer.wav");
        assertThat(answer.getTextAnswer()).isNull();
        assertThat(answer.getAwardedRawScore()).isNull();
        assertThat(answer.getGradedAt()).isNull();
    }

    @Test
    void anAnswerGradedOnTheSpotIsNotWaitingForMarks() {
        AttemptAnswer answer = AttemptAnswer.graded(UUID.randomUUID(), UUID.randomUUID(), false, BigDecimal.ZERO,
                Instant.now());

        assertThat(answer.getGradingStatus()).isEqualTo(AnswerGradingStatus.GRADED);
        assertThat(answer.getAwardedRawScore()).isEqualByComparingTo("0");
        assertThat(answer.getGradedAt()).isNotNull();
    }

    @Test
    void aWrittenAnswerWithoutTextIsRefused() {
        assertThatThrownBy(() -> AttemptAnswer.written(UUID.randomUUID(), UUID.randomUUID(), " ", Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AttemptAnswer.written(UUID.randomUUID(), UUID.randomUUID(), null, Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSpokenAnswerWithoutARecordingIsRefused() {
        assertThatThrownBy(() -> AttemptAnswer.spoken(UUID.randomUUID(), UUID.randomUUID(), "", Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AttemptAnswer.spoken(UUID.randomUUID(), UUID.randomUUID(), null, Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static AttemptAnswer essay() {
        return AttemptAnswer.written(UUID.randomUUID(), UUID.randomUUID(), "My essay",
                Instant.parse("2026-11-29T10:00:00Z"));
    }

    @Test
    void anAnswerAwaitingMarksTakesTheMarksOfTheFirstGradingWhateverItsRevision() {
        AttemptAnswer answer = essay();
        Instant gradedAt = Instant.parse("2026-11-29T11:00:00Z");

        answer.recordGrade(new BigDecimal("7.00"), gradedAt, 1);

        assertThat(answer.isAwaitingGrade()).isFalse();
        assertThat(answer.getGradingStatus()).isEqualTo(AnswerGradingStatus.GRADED);
        assertThat(answer.getAwardedRawScore()).isEqualByComparingTo("7");
        assertThat(answer.getGradedAt()).isEqualTo(gradedAt);
        assertThat(answer.getGradingRevision()).isEqualTo(1);
    }

    @Test
    void theSameRevisionAgainChangesNothing() {
        AttemptAnswer answer = essay();
        Instant gradedAt = Instant.parse("2026-11-29T11:00:00Z");
        answer.recordGrade(new BigDecimal("7.00"), gradedAt, 1);

        answer.recordGrade(new BigDecimal("5.00"), gradedAt.plusSeconds(60), 1);

        assertThat(answer.getAwardedRawScore()).isEqualByComparingTo("7");
        assertThat(answer.getGradedAt()).isEqualTo(gradedAt);
        assertThat(answer.getGradingRevision()).isEqualTo(1);
    }

    @Test
    void aNewerRevisionReplacesTheMarks() {
        AttemptAnswer answer = essay();
        answer.recordGrade(new BigDecimal("7.00"), Instant.parse("2026-11-29T11:00:00Z"), 1);
        Instant correctedAt = Instant.parse("2026-11-30T09:00:00Z");

        answer.recordGrade(new BigDecimal("5.00"), correctedAt, 2);

        assertThat(answer.getAwardedRawScore()).isEqualByComparingTo("5");
        assertThat(answer.getGradedAt()).isEqualTo(correctedAt);
        assertThat(answer.getGradingRevision()).isEqualTo(2);
    }

    @Test
    void anOlderRevisionChangesNothing() {
        AttemptAnswer answer = essay();
        Instant correctedAt = Instant.parse("2026-11-30T09:00:00Z");
        answer.recordGrade(new BigDecimal("5.00"), correctedAt, 2);

        answer.recordGrade(new BigDecimal("7.00"), Instant.parse("2026-11-29T11:00:00Z"), 1);

        assertThat(answer.getAwardedRawScore()).isEqualByComparingTo("5");
        assertThat(answer.getGradedAt()).isEqualTo(correctedAt);
        assertThat(answer.getGradingRevision()).isEqualTo(2);
    }

    @Test
    void theTimestampDecidesNothing() {
        AttemptAnswer answer = essay();
        answer.recordGrade(new BigDecimal("7.00"), Instant.parse("2026-11-30T09:00:00Z"), 1);
        Instant earlier = Instant.parse("2026-11-29T11:00:00Z");

        answer.recordGrade(new BigDecimal("5.00"), earlier, 2);

        assertThat(answer.getAwardedRawScore()).isEqualByComparingTo("5");
        assertThat(answer.getGradedAt()).isEqualTo(earlier);
    }

    @Test
    void anAnswerGradedOnTheSpotStartsAtRevisionZero() {
        AttemptAnswer answer = AttemptAnswer.graded(UUID.randomUUID(), UUID.randomUUID(), true, BigDecimal.ONE,
                Instant.now());

        assertThat(answer.getGradingRevision()).isZero();
    }
}
