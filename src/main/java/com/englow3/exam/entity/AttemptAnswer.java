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

    /** What the learner typed on a TEXT_ENTRY question, as submitted; null on a choice question. */
    @Column(name = "text_answer", updatable = false)
    private String textAnswer;

    @Column(name = "is_correct", nullable = false)
    private boolean correct;

    @Column(name = "awarded_raw_score", nullable = false)
    private BigDecimal awardedRawScore;

    @Enumerated(EnumType.STRING)
    @Column(name = "grading_status", nullable = false)
    private AnswerGradingStatus gradingStatus;

    @Column(name = "answered_at", nullable = false)
    private Instant answeredAt;

    @Column(name = "graded_at")
    private Instant gradedAt;
    private String audioObjectKey;
    private int gradingRevision;
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String promptSnapshot;
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String gradingReport;

    protected AttemptAnswer() {
    }

    public static AttemptAnswer pending(UUID attemptId, UUID questionId, String text, String audioKey, String snapshot,
            Instant now) {
        if ((text == null || text.isBlank()) && (audioKey == null || audioKey.isBlank()))
            throw new IllegalArgumentException("A pending answer must have a response");
        AttemptAnswer answer = graded(attemptId, questionId, text, false, BigDecimal.ZERO, now);
        answer.audioObjectKey = audioKey;
        answer.promptSnapshot = java.util.Objects.requireNonNull(snapshot);
        answer.gradingStatus = AnswerGradingStatus.PENDING;
        answer.gradedAt = null;
        return answer;
    }

    public boolean applyGrading(int revision, BigDecimal band, BigDecimal maximum, String report, Instant at) {
        if (revision <= gradingRevision)
            return false;
        if (band == null || band.signum() < 0 || band.compareTo(BigDecimal.valueOf(9)) > 0)
            throw new IllegalArgumentException("Invalid grading band");
        awardedRawScore = maximum.multiply(band).divide(BigDecimal.valueOf(9), 2, java.math.RoundingMode.HALF_UP);
        gradingRevision = revision;
        gradingReport = report;
        gradingStatus = AnswerGradingStatus.GRADED;
        gradedAt = at;
        return true;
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
}
