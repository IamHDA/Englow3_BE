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

        assertThat(answer.getGradingStatus()).isEqualTo(AnswerGradingStatus.AWAITING_MARKS);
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

        assertThat(answer.getGradingStatus()).isEqualTo(AnswerGradingStatus.AWAITING_MARKS);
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
}
