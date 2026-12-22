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

@Entity
@Table(name = "answer_gradings")
@Getter
public class AnswerGrading extends BasePersistedEntity {
    private UUID answerId;
    private int revision;
    private UUID submittedBy;
    private UUID promptAuthorId;
    /** The AI's mark is the result, with no teacher to confirm it: a practice answer. */
    private boolean aiFinal;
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
    /** What the AI would mark. A teacher still has to confirm or replace it, so it never reaches the learner. */
    private BigDecimal aiOverall;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String aiReport;
    @Column(columnDefinition = "text")
    private String aiTranscript;
    private Instant aiDraftedAt;

    protected AnswerGrading() {
    }

    public static AnswerGrading request(UUID answerId, UUID submittedBy, UUID promptAuthorId, GradingSkill skill,
            String promptSnapshot, String answerText, String audioObjectKey, Instant now) {
        // ------------- [1]. Writing needs text, speaking needs a recording -------------
        if (skill == GradingSkill.WRITING && (answerText == null || answerText.isBlank())) {
            throw new BadRequestException("GRADING_ANSWER_EMPTY", "There is no writing to mark");
        }
        boolean carriesItsAnswer = skill == GradingSkill.WRITING ? audioObjectKey == null
                : audioObjectKey != null && !audioObjectKey.isBlank() && answerText == null;
        if (promptSnapshot == null || promptSnapshot.isBlank() || !carriesItsAnswer) {
            throw new BadRequestException("GRADING_REQUEST_INVALID",
                    "A grading needs the prompt, and text for writing or a recording for speaking");
        }
        // ------------- [2]. Queue the first revision -------------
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

    /** Lets the AI's mark stand on its own. Decided at hand-in, before the answer reaches the AI. */
    public void letTheAiDecide() {
        aiFinal = true;
    }

    /** The caller acted on the revision it saw; a newer one means someone changed the grading meanwhile. */
    public void requireRevision(int expectedRevision) {
        if (revision != expectedRevision) {
            throw new ConflictException("CONTENT_CHANGED", "The grading changed. Reload and try again");
        }
    }

    /** Only a grading still waiting for a person, at the revision the caller saw, is handed to a reviewer. */
    public void requireAssignableAt(int expectedRevision) {
        requireRevision(expectedRevision);
        if (status != AnswerGradingStatus.NEEDS_REVIEW) {
            throw new ConflictException("CONTENT_CHANGED", "The grading changed. Reload and try again");
        }
    }

    public boolean completeByAi(String report, BigDecimal overall, String transcript, Instant now) {
        if (status != AnswerGradingStatus.QUEUED) {
            return false;
        }
        finish(report, overall, transcript, now);
        return true;
    }

    /** The AI proposes a mark; the grading waits in the review queue until a teacher confirms or replaces it. */
    public boolean draftByAi(String report, BigDecimal overall, String transcript, Instant now) {
        boolean waitingForTheAi = status == AnswerGradingStatus.QUEUED;
        boolean askedByAPerson = status == AnswerGradingStatus.NEEDS_REVIEW && aiReport == null;
        if (!waitingForTheAi && !askedByAPerson) {
            return false;
        }
        aiReport = report;
        aiOverall = overall;
        aiTranscript = transcript;
        aiDraftedAt = now;
        status = AnswerGradingStatus.NEEDS_REVIEW;
        errorCode = null;
        return true;
    }

    /** Whether the grading waits for a person and the AI has not drafted a mark for it. */
    public boolean awaitsAiDraft() {
        return status == AnswerGradingStatus.NEEDS_REVIEW && aiReport == null;
    }

    /** A teacher may ask the AI for a draft only while the grading waits for a person and has none yet. */
    public void requireAiDraftable() {
        if (status != AnswerGradingStatus.NEEDS_REVIEW) {
            throw new ConflictException("CONTENT_CHANGED", "The grading changed. Reload and try again");
        }
        if (aiReport != null) {
            throw new ConflictException("AI_DRAFT_EXISTS", "The AI already drafted a mark for this grading");
        }
    }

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

    public AnswerGrading correct(UUID administratorId, String report, BigDecimal overall, String note, Instant now) {
        // ------------- [1]. Only a completed grading can be corrected, by a reviewer with a note -------------
        if (status != AnswerGradingStatus.COMPLETED) {
            throw new ConflictException("GRADING_NOT_CORRECTABLE", "Only a completed grading can be corrected");
        }
        requireReviewer(administratorId, note);
        // ------------- [2]. The correction is a new revision of the same answer -------------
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
            throw new ForbiddenException("A reviewer cannot grade their own submission");
        }
        if (note == null || note.isBlank()) {
            throw new BadRequestException("REVIEW_NOTE_REQUIRED", "Explain the assessment");
        }
    }
}
