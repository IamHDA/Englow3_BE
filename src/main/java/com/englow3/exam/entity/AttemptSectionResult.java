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

/**
 * One section of an attempt: where it is - its status and its own clock - and, once marked, what it came to: its points
 * and, where the certificate publishes a conversion for a whole section, the band.
 * <p>
 * A section is NOT_STARTED until opened, then IN_PROGRESS until it is submitted (SUBMITTED, locked) or its clock runs
 * out (EXPIRED); SKIPPED is a section the paper allows leaving out. It changes state only through {@link ExamAttempt},
 * which holds the rules that involve the attempt. {@link #of} is the scoring path of a single-sitting attempt, which
 * writes a section already SUBMITTED.
 * <p>
 * A section <b>awaits marks</b> while it is SUBMITTED and has no raw score. One scored when it is handed in (Listening,
 * Reading) never does; one graded by criteria (Writing, Speaking) does until its marks arrive.
 */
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

    /**
     * The section's band: from the certificate's conversion for Listening and Reading, from the marks of its answers
     * for Writing and Speaking. Null where neither applies (including every practice).
     */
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

    /** The section's own clock, never later than the attempt's deadline; null until the section is opened. */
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

    /** A section of an attempt with a submission window, there from the start and waiting to be opened. */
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

    /**
     * Not tied to the clock: when time runs out the last accepted draft is what gets submitted, which is the service's
     * call, as it is for a single sitting today.
     */
    void submit(Instant now) {
        if (status != AttemptSectionStatus.IN_PROGRESS) {
            throw new ConflictException("SECTION_NOT_OPEN",
                    "Only an open section can be submitted; this one is %s".formatted(status));
        }
        this.status = AttemptSectionStatus.SUBMITTED;
        this.submittedAt = now;
    }

    /** The section is open and its clock has not run out; changes nothing. */
    void requireOpen(Instant now) {
        if (status != AttemptSectionStatus.IN_PROGRESS) {
            throw new ConflictException("SECTION_NOT_OPEN", "This section is %s, not open".formatted(status));
        }
        if (!now.isBefore(expiresAt)) {
            throw new ConflictException("SECTION_TIME_UP", "The time for this section has run out");
        }
    }

    void mark(BigDecimal rawScore, int correctAnswerCount, BigDecimal convertedScore) {
        this.rawScore = rawScore;
        this.correctAnswerCount = correctAnswerCount;
        this.convertedScore = convertedScore;
    }

    /** Open, with its clock run out: the learner can no longer hand it in, and it is still to be closed. */
    public boolean isOverdue(Instant now) {
        return status == AttemptSectionStatus.IN_PROGRESS && !now.isBefore(expiresAt);
    }

    /** Closes an open section whose clock has run out; any other call changes nothing, so a sweep can repeat it. */
    void expire(Instant now) {
        if (isOverdue(now)) {
            status = AttemptSectionStatus.EXPIRED;
        }
    }

    /** Closes a section the learner will not finish: one never opened, or one open but not handed in. */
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

    /** Nothing more is needed from the learner: the section was handed in, or the paper let it be left out. */
    public boolean isComplete() {
        return status == AttemptSectionStatus.SUBMITTED || status == AttemptSectionStatus.SKIPPED;
    }

    boolean isAwaitingMarks() {
        return status == AttemptSectionStatus.SUBMITTED && rawScore == null;
    }
}
