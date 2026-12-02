package com.englow3.exam.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import com.englow3.shared.persistence.BasePersistedEntity;
import lombok.Getter;

@Entity
@Table(name = "attempt_answers")
@Getter
public class AttemptAnswer extends BasePersistedEntity {

    @Column(name = "exam_attempt_id", nullable = false, updatable = false)
    private UUID examAttemptId;

    @Column(name = "question_id", nullable = false, updatable = false)
    private UUID questionId;

    /** What the learner typed on a TEXT_ENTRY question or wrote on a WRITTEN_RESPONSE one, as submitted; else null. */
    @Column(name = "text_answer", updatable = false)
    private String textAnswer;

    /** The sealed recording of a SPOKEN_RESPONSE answer in the speaking bucket; null on any other question. */
    @Column(name = "audio_object_key", updatable = false)
    private String audioObjectKey;

    @Column(name = "is_correct", nullable = false)
    private boolean correct;

    /** Null while the answer awaits its marks. */
    @Column(name = "awarded_raw_score")
    private BigDecimal awardedRawScore;

    @Enumerated(EnumType.STRING)
    @Column(name = "grading_status", nullable = false)
    private AnswerGradingStatus gradingStatus;

    @Column(name = "answered_at", nullable = false)
    private Instant answeredAt;

    @Column(name = "graded_at")
    private Instant gradedAt;

    /** The revision of the grading whose marks are held; 0 until one is, and on an answer graded on the spot. */
    @Column(name = "grading_revision", nullable = false)
    private int gradingRevision;

    protected AttemptAnswer() {
    }

    public static AttemptAnswer graded(UUID attemptId, UUID questionId, boolean correct, BigDecimal awardedRawScore,
            Instant now) {
        return graded(attemptId, questionId, null, correct, awardedRawScore, now);
    }

    public static AttemptAnswer graded(UUID attemptId, UUID questionId, String textAnswer, boolean correct,
            BigDecimal awardedRawScore, Instant now) {
        AttemptAnswer answer = new AttemptAnswer();
        answer.id = UUID.randomUUID();
        answer.examAttemptId = attemptId;
        answer.questionId = questionId;
        answer.textAnswer = textAnswer;
        answer.correct = correct;
        answer.awardedRawScore = awardedRawScore;
        answer.gradingStatus = AnswerGradingStatus.GRADED;
        answer.answeredAt = now;
        answer.gradedAt = now;
        return answer;
    }

    /** A written answer handed in, with nothing awarded until {@code grading} marks it. */
    public static AttemptAnswer written(UUID attemptId, UUID questionId, String textAnswer, Instant now) {
        if (textAnswer == null || textAnswer.isBlank()) {
            throw new IllegalArgumentException("A written answer carries its text");
        }
        return awaitingMarks(attemptId, questionId, textAnswer, null, now);
    }

    /** A spoken answer handed in, with nothing awarded until {@code grading} marks it. */
    public static AttemptAnswer spoken(UUID attemptId, UUID questionId, String audioObjectKey, Instant now) {
        if (audioObjectKey == null || audioObjectKey.isBlank()) {
            throw new IllegalArgumentException("A spoken answer carries its recording");
        }
        return awaitingMarks(attemptId, questionId, null, audioObjectKey, now);
    }

    /**
     * Takes the marks of a grading. An answer awaiting marks takes any; a marked one takes only a higher revision than
     * the one it holds - an administrator's correction. The same revision again, or a lower one, changes nothing.
     * {@code gradedAt} is kept as data, not compared.
     */
    public void mark(BigDecimal awardedRawScore, Instant gradedAt, int revision) {
        if (gradingStatus == AnswerGradingStatus.GRADED && revision <= this.gradingRevision) {
            return;
        }
        this.awardedRawScore = awardedRawScore;
        this.gradedAt = gradedAt;
        this.gradingRevision = revision;
        this.gradingStatus = AnswerGradingStatus.GRADED;
    }

    public boolean isAwaitingMarks() {
        return gradingStatus == AnswerGradingStatus.AWAITING_MARKS;
    }

    private static AttemptAnswer awaitingMarks(UUID attemptId, UUID questionId, String textAnswer,
            String audioObjectKey, Instant now) {
        AttemptAnswer answer = new AttemptAnswer();
        answer.id = UUID.randomUUID();
        answer.examAttemptId = attemptId;
        answer.questionId = questionId;
        answer.textAnswer = textAnswer;
        answer.audioObjectKey = audioObjectKey;
        answer.gradingStatus = AnswerGradingStatus.AWAITING_MARKS;
        answer.answeredAt = now;
        return answer;
    }
}
