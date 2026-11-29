package com.englow3.grading.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;

/**
 * One marking of one answer. Once it has a result it is never changed: a correction is a new row with the next
 * revision, so what the learner was shown before stays on record.
 * <p>
 * States, carried over from the assessment attempt minus DRAFT (the answer is complete before grading starts):
 * <ul>
 * <li>{@code QUEUED} - the AI has been asked and has not answered.</li>
 * <li>{@code NEEDS_REVIEW} - a person must mark it.</li>
 * <li>{@code COMPLETED} - it has a report. Final.</li>
 * <li>{@code FAILED} - no longer entered: when the AI gives up the grading goes straight to a person. Only a row stored
 * before that can be here, and it waits for someone to send it to a person.</li>
 * </ul>
 * Transitions: {@code QUEUED -> COMPLETED} ({@link #completeByAi}), {@code QUEUED -> NEEDS_REVIEW} ({@link #fail}, or
 * {@link #sendToReview} when someone decides), {@code FAILED -> NEEDS_REVIEW} ({@link #sendToReview}),
 * {@code NEEDS_REVIEW -> COMPLETED} ({@link #completeByReviewer}). {@link #correct} leaves this row as it is and
 * returns the {@code COMPLETED} row of the next revision.
 * <p>
 * The report's shape and the mean of its four criteria are checked by {@code GradingRubric} before they get here.
 */
@Entity
@Table(name = "answer_gradings")
@Getter
public class AnswerGrading extends BasePersistedEntity {
    private UUID answerId;
    private int revision;
    private UUID submittedBy;
    private UUID promptAuthorId;
    @Enumerated(EnumType.STRING)
    private GradingSkill skill;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String promptSnapshot;
    @Column(columnDefinition = "text")
    private String answerText;
    private String audioObjectKey;
    @Enumerated(EnumType.STRING)
    private AnswerGradingStatus status;
    private BigDecimal overall;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String report;
    @Column(columnDefinition = "text")
    private String transcript;
    private String errorCode;
    private UUID reviewerId;
    @Column(columnDefinition = "text")
    private String note;
    private Instant createdAt;
    private Instant gradedAt;

    protected AnswerGrading() {
    }

    /**
     * The first marking of an answer, waiting for the AI. Writing carries text, speaking carries a recording. The
     * prompt's author, when known, is who marks it if nobody is assigned.
     */
    public static AnswerGrading request(UUID answerId, UUID submittedBy, UUID promptAuthorId, GradingSkill skill,
            String promptSnapshot, String answerText, String audioObjectKey, Instant now) {
        if (skill == GradingSkill.WRITING && (answerText == null || answerText.isBlank())) {
            throw new BadRequestException("GRADING_ANSWER_EMPTY", "There is no writing to mark");
        }
        boolean carriesItsAnswer = skill == GradingSkill.WRITING ? audioObjectKey == null
                : audioObjectKey != null && !audioObjectKey.isBlank() && answerText == null;
        if (promptSnapshot == null || promptSnapshot.isBlank() || !carriesItsAnswer) {
            throw new BadRequestException("GRADING_REQUEST_INVALID",
                    "A grading needs the prompt, and text for writing or a recording for speaking");
        }
        AnswerGrading grading = new AnswerGrading();
        grading.id = UUID.randomUUID();
        grading.answerId = answerId;
        grading.revision = 1;
        grading.submittedBy = submittedBy;
        grading.promptAuthorId = promptAuthorId;
        grading.skill = skill;
        grading.promptSnapshot = promptSnapshot;
        grading.answerText = answerText;
        grading.audioObjectKey = audioObjectKey;
        grading.status = AnswerGradingStatus.QUEUED;
        grading.createdAt = now;
        return grading;
    }

    /**
     * The AI's result. Delivery may repeat and a result may arrive after the marking moved on, so anything but a
     * waiting {@code QUEUED} row is ignored.
     *
     * @return whether the result was recorded
     */
    public boolean completeByAi(String report, BigDecimal overall, String transcript, Instant now) {
        if (status != AnswerGradingStatus.QUEUED) {
            return false;
        }
        finish(report, overall, transcript, now);
        return true;
    }

    /**
     * The AI gave up, so a person marks it. Anything but a waiting {@code QUEUED} row is ignored: delivery may repeat.
     */
    public void fail() {
        if (status == AnswerGradingStatus.QUEUED) {
            sendToReview();
        }
    }

    public void sendToReview() {
        if (status != AnswerGradingStatus.QUEUED && status != AnswerGradingStatus.FAILED) {
            throw new ConflictException("GRADING_STATE_INVALID", "The grading is " + status);
        }
        status = AnswerGradingStatus.NEEDS_REVIEW;
        errorCode = null;
    }

    public void completeByReviewer(UUID reviewerId, String report, BigDecimal overall, String transcript, String note,
            Instant now) {
        if (status != AnswerGradingStatus.NEEDS_REVIEW) {
            throw new ConflictException("GRADING_NOT_REVIEWABLE", "The grading is not waiting for a reviewer");
        }
        requireReviewer(reviewerId, note);
        finish(report, overall, transcript, now);
        this.reviewerId = reviewerId;
        this.note = note.strip();
    }

    /** An administrator's correction of a completed marking: a new row, the next revision of the answer's marking. */
    public AnswerGrading correct(UUID administratorId, String report, BigDecimal overall, String note, Instant now) {
        if (status != AnswerGradingStatus.COMPLETED) {
            throw new ConflictException("GRADING_NOT_CORRECTABLE", "Only a completed grading can be corrected");
        }
        requireReviewer(administratorId, note);
        AnswerGrading correction = new AnswerGrading();
        correction.id = UUID.randomUUID();
        correction.answerId = answerId;
        correction.revision = revision + 1;
        correction.submittedBy = submittedBy;
        correction.promptAuthorId = promptAuthorId;
        correction.skill = skill;
        correction.promptSnapshot = promptSnapshot;
        correction.answerText = answerText;
        correction.audioObjectKey = audioObjectKey;
        correction.createdAt = now;
        correction.finish(report, overall, transcript, now);
        correction.reviewerId = administratorId;
        correction.note = note.strip();
        return correction;
    }

    private void finish(String report, BigDecimal overall, String transcript, Instant now) {
        this.report = report;
        this.overall = overall;
        this.transcript = transcript;
        status = AnswerGradingStatus.COMPLETED;
        errorCode = null;
        gradedAt = now;
    }

    private void requireReviewer(UUID reviewerId, String note) {
        if (reviewerId.equals(submittedBy)) {
            throw new ForbiddenException("REVIEW_OWN_SUBMISSION", "A reviewer cannot grade their own submission");
        }
        if (note == null || note.isBlank()) {
            throw new BadRequestException("REVIEW_NOTE_REQUIRED", "Explain the assessment");
        }
    }
}
