package com.englow3.exam.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.englow3.shared.error.ConflictException;
import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "attempt_section_results")
@Getter
public class AttemptSectionResult extends BasePersistedEntity {

    @Column(name = "exam_attempt_id", nullable = false, updatable = false)
    private UUID examAttemptId;

    @Enumerated(EnumType.STRING)
    @Column(name = "section_type", nullable = false, updatable = false)
    private SectionType sectionType;

    @Column(name = "raw_score")
    private BigDecimal rawScore;

    @Column(name = "max_raw_score", nullable = false)
    private BigDecimal maxRawScore;

    @Column(name = "converted_score")
    private BigDecimal convertedScore;

    @Column(name = "correct_answer_count")
    private Integer correctAnswerCount;

    @Column(name = "question_count", nullable = false)
    private int questionCount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AttemptSectionStatus status;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    protected AttemptSectionResult() {
    }

    public static AttemptSectionResult of(UUID attemptId, SectionType sectionType, BigDecimal rawScore,
            BigDecimal maxRawScore, BigDecimal convertedScore, int correctAnswerCount, int questionCount,
            Instant submittedAt) {
        AttemptSectionResult result = new AttemptSectionResult();
        result.id = UUID.randomUUID();
        result.examAttemptId = attemptId;
        result.sectionType = sectionType;
        result.rawScore = rawScore;
        result.maxRawScore = maxRawScore;
        result.convertedScore = convertedScore;
        result.correctAnswerCount = correctAnswerCount;
        result.questionCount = questionCount;
        result.status = AttemptSectionStatus.SUBMITTED;
        result.submittedAt = submittedAt;
        return result;
    }

    public static AttemptSectionResult notStarted(UUID attemptId, SectionType sectionType, BigDecimal maxRawScore,
            int questionCount) {
        AttemptSectionResult result = new AttemptSectionResult();
        result.id = UUID.randomUUID();
        result.examAttemptId = attemptId;
        result.sectionType = sectionType;
        result.maxRawScore = maxRawScore;
        result.questionCount = questionCount;
        result.status = AttemptSectionStatus.NOT_STARTED;
        return result;
    }

    void open(Instant now, Instant expiresAt) {
        if (status != AttemptSectionStatus.NOT_STARTED) {
            throw new ConflictException("SECTION_NOT_OPENABLE",
                    "A section opens once; this one is %s".formatted(status));
        }
        this.status = AttemptSectionStatus.IN_PROGRESS;
        this.startedAt = now;
        this.expiresAt = expiresAt;
    }

    void submit(Instant now) {
        if (status != AttemptSectionStatus.IN_PROGRESS) {
            throw new ConflictException("SECTION_NOT_OPEN",
                    "Only an open section can be submitted; this one is %s".formatted(status));
        }
        this.status = AttemptSectionStatus.SUBMITTED;
        this.submittedAt = now;
    }

    void requireOpen(Instant now) {
        if (status != AttemptSectionStatus.IN_PROGRESS) {
            throw new ConflictException("SECTION_NOT_OPEN", "This section is %s, not open".formatted(status));
        }
        if (!now.isBefore(expiresAt)) {
            throw new ConflictException("SECTION_TIME_UP", "The time for this section has run out");
        }
    }

    void requireHandInOpen(Instant now) {
        if (status != AttemptSectionStatus.IN_PROGRESS) {
            throw new ConflictException("SECTION_NOT_OPEN", "This section is %s, not open".formatted(status));
        }
        if (!now.isBefore(expiresAt.plus(ExamAttempt.HAND_IN_GRACE))) {
            throw new ConflictException("SECTION_TIME_UP", "The time for this section has run out");
        }
    }

    /** When a hand-in sent now counts as made: a late one within the grace is dated at the section's end. */
    public Instant handedInAt(Instant now) {
        return now.isBefore(expiresAt) ? now : expiresAt;
    }

    void recordScore(BigDecimal rawScore, int correctAnswerCount, BigDecimal convertedScore) {
        this.rawScore = rawScore;
        this.correctAnswerCount = correctAnswerCount;
        this.convertedScore = convertedScore;
    }

    public boolean isOverdue(Instant now) {
        return status == AttemptSectionStatus.IN_PROGRESS && !now.isBefore(expiresAt);
    }

    void expire(Instant now) {
        if (isOverdue(now)) {
            status = AttemptSectionStatus.EXPIRED;
        }
    }

    void closeUnfinished() {
        if (status == AttemptSectionStatus.NOT_STARTED || status == AttemptSectionStatus.IN_PROGRESS) {
            status = AttemptSectionStatus.EXPIRED;
        }
    }

    void skip() {
        if (status != AttemptSectionStatus.NOT_STARTED) {
            throw new ConflictException("SECTION_NOT_SKIPPABLE",
                    "Only a section nobody has opened can be skipped; this one is %s".formatted(status));
        }
        this.status = AttemptSectionStatus.SKIPPED;
    }

    boolean isRunning(Instant now) {
        return status == AttemptSectionStatus.IN_PROGRESS && now.isBefore(expiresAt);
    }

    // An overdue section is over even before the sweeper closes it: its clock can no longer take answers.
    boolean isOver(Instant now) {
        return isComplete() || status == AttemptSectionStatus.EXPIRED || isOverdue(now);
    }

    public boolean isComplete() {
        return status == AttemptSectionStatus.SUBMITTED || status == AttemptSectionStatus.SKIPPED;
    }

    boolean isAwaitingGrade() {
        return status == AttemptSectionStatus.SUBMITTED && rawScore == null;
    }
}
