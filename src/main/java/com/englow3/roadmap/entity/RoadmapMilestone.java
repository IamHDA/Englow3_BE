package com.englow3.roadmap.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.annotations.UpdateTimestamp;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;

/**
 * The test that closes a stage: a mock paper at a score, or the level check - a sitting of the LEVEL_CHECK paper - at a
 * band. A result is taken once per sitting and only from a sitting that is finished and scored - the service
 * establishes that the sitting is the learner's own before it gets here.
 */
@Entity
@Table(name = "roadmap_milestones")
@Getter
public class RoadmapMilestone extends BasePersistedEntity {

    private UUID stageId;
    @Enumerated(EnumType.STRING)
    private MilestoneKind kind;
    /** Null only on a row from before D-EXAM-1, which named a full test; such a milestone is never passed. */
    private UUID examId;
    private BigDecimal requiredScore;
    @Enumerated(EnumType.STRING)
    private CefrLevel requiredLevel;
    private UUID resultExamAttemptId;
    private BigDecimal resultScore;
    @Enumerated(EnumType.STRING)
    private CefrLevel resultLevel;
    private int attemptCount;
    @Enumerated(EnumType.STRING)
    private MilestoneStatus status;
    private Instant achievedAt;
    @UpdateTimestamp
    private Instant updatedAt;

    protected RoadmapMilestone() {
    }

    public static RoadmapMilestone mockExam(UUID id, UUID stageId, UUID examId, BigDecimal requiredScore) {
        if (examId == null || requiredScore == null || requiredScore.signum() <= 0) {
            throw new BadRequestException("ROADMAP_MILESTONE_INVALID", "A mock milestone needs a paper and a score");
        }
        RoadmapMilestone milestone = base(id, stageId, MilestoneKind.CERTIFICATE_MOCK);
        milestone.examId = examId;
        milestone.requiredScore = requiredScore;
        return milestone;
    }

    public static RoadmapMilestone levelCheck(UUID id, UUID stageId, CefrLevel requiredLevel) {
        if (requiredLevel == null) {
            throw new BadRequestException("ROADMAP_MILESTONE_INVALID", "A level milestone needs a band");
        }
        RoadmapMilestone milestone = base(id, stageId, MilestoneKind.LEVEL_CHECK);
        milestone.requiredLevel = requiredLevel;
        return milestone;
    }

    private static RoadmapMilestone base(UUID id, UUID stageId, MilestoneKind kind) {
        RoadmapMilestone milestone = new RoadmapMilestone();
        milestone.id = Objects.requireNonNull(id);
        milestone.stageId = Objects.requireNonNull(stageId);
        milestone.kind = kind;
        milestone.status = MilestoneStatus.PENDING;
        return milestone;
    }

    /**
     * A sitting of the mock paper.
     *
     * @param examId
     *            the paper the sitting was of
     * @param scored
     *            the sitting is finished and graded
     * @param full
     *            the whole paper rather than a practice of chosen parts
     * @param score
     *            on the certificate's scale: TOEIC points, or the IELTS overall band
     */
    public void recordMockSitting(UUID attemptId, UUID examId, boolean scored, boolean full, BigDecimal score,
            Instant now) {
        requireKind(MilestoneKind.CERTIFICATE_MOCK);
        requireOpenFor(attemptId.equals(resultExamAttemptId));
        if (!examId.equals(this.examId)) {
            throw new BadRequestException("MILESTONE_WRONG_EXAM", "That sitting is of a different paper");
        }
        if (!scored || !full || score == null) {
            throw new BadRequestException("MILESTONE_RESULT_NOT_SCORED",
                    "Only a finished, scored sitting of the whole paper counts");
        }
        resultExamAttemptId = attemptId;
        resultScore = score;
        settle(score.compareTo(requiredScore) >= 0, now);
    }

    /** A scored sitting of the level-check paper, kept as the milestone's result attempt. */
    public void recordLevelCheck(UUID examAttemptId, CefrLevel level, Instant now) {
        requireKind(MilestoneKind.LEVEL_CHECK);
        requireOpenFor(examAttemptId.equals(resultExamAttemptId));
        if (level == null) {
            throw new BadRequestException("MILESTONE_RESULT_NOT_SCORED", "The level check is not complete");
        }
        resultExamAttemptId = examAttemptId;
        resultLevel = level;
        settle(level.compareTo(requiredLevel) >= 0, now);
    }

    private void settle(boolean passed, Instant now) {
        attemptCount++;
        status = passed ? MilestoneStatus.PASSED : MilestoneStatus.FAILED;
        if (passed) {
            achievedAt = now;
        }
    }

    private void requireKind(MilestoneKind expected) {
        if (kind != expected) {
            throw new BadRequestException("MILESTONE_KIND_MISMATCH", "This milestone is not passed that way");
        }
    }

    private void requireOpenFor(boolean sameSitting) {
        if (sameSitting) {
            throw new ConflictException("MILESTONE_RESULT_RECORDED", "That sitting is already recorded");
        }
        if (status == MilestoneStatus.PASSED) {
            throw new ConflictException("MILESTONE_ALREADY_PASSED", "This milestone is already passed");
        }
    }
}
