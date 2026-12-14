package com.englow3.roadmap.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "learning_roadmaps")
@Getter
public class LearningRoadmap extends BasePersistedEntity {

    private UUID userId;
    @Enumerated(EnumType.STRING)
    private RoadmapStatus status;
    @Enumerated(EnumType.STRING)
    private RoadmapGoalType goalType;
    private String targetCertificate;
    private BigDecimal targetScore;
    @Enumerated(EnumType.STRING)
    private CefrLevel targetLevel;
    private LocalDate targetDate;
    @Enumerated(EnumType.STRING)
    private CefrLevel startLevel;
    private BigDecimal startScore;
    private Integer dailyMinutes;
    private String modelName;
    private String promptVersion;
    private String failureCode;
    private UUID pendingJobToken;
    @Enumerated(EnumType.STRING)
    private AdjustmentReason pendingReason;
    @CreationTimestamp
    @Column(updatable = false)
    private Instant createdAt;
    @UpdateTimestamp
    private Instant updatedAt;
    private Instant completedAt;

    protected LearningRoadmap() {
    }

    public static LearningRoadmap forCertificate(UUID id, UUID userId, String certificate, BigDecimal targetScore,
            LocalDate targetDate, CefrLevel startLevel, BigDecimal startScore, Integer dailyMinutes, UUID token) {
        if (certificate == null || targetScore == null) {
            throw new BadRequestException("ROADMAP_GOAL_INCOMPLETE",
                    "A certificate goal needs a certificate and score");
        }
        LearningRoadmap roadmap = base(id, userId, RoadmapGoalType.CERTIFICATE, targetDate, startLevel, dailyMinutes,
                token);
        roadmap.targetCertificate = certificate;
        roadmap.targetScore = targetScore;
        roadmap.startScore = startScore;
        return roadmap;
    }

    public static LearningRoadmap forLevel(UUID id, UUID userId, CefrLevel targetLevel, LocalDate targetDate,
            CefrLevel startLevel, Integer dailyMinutes, UUID token) {
        if (targetLevel == null) {
            throw new BadRequestException("ROADMAP_GOAL_INCOMPLETE", "A level goal needs a target level");
        }
        if (startLevel != null && !targetLevel.isAbove(startLevel)) {
            throw new BadRequestException("ROADMAP_TARGET_NOT_ABOVE_START",
                    "The target level must be above the starting level");
        }
        LearningRoadmap roadmap = base(id, userId, RoadmapGoalType.LEVEL, targetDate, startLevel, dailyMinutes, token);
        roadmap.targetLevel = targetLevel;
        return roadmap;
    }

    private static LearningRoadmap base(UUID id, UUID userId, RoadmapGoalType goalType, LocalDate targetDate,
            CefrLevel startLevel, Integer dailyMinutes, UUID token) {
        // ------------- [1]. The starting level must be known -------------
        if (startLevel == null) {
            throw new BadRequestException("ROADMAP_LEVEL_UNKNOWN", "The starting level is not known yet");
        }
        // ------------- [2]. A roadmap waiting for its plan -------------
        LearningRoadmap roadmap = new LearningRoadmap();
        roadmap.id = Objects.requireNonNull(id);
        roadmap.userId = Objects.requireNonNull(userId);
        roadmap.goalType = goalType;
        roadmap.targetDate = targetDate;
        roadmap.startLevel = startLevel;
        roadmap.dailyMinutes = dailyMinutes;
        roadmap.status = RoadmapStatus.GENERATING;
        roadmap.pendingJobToken = Objects.requireNonNull(token);
        return roadmap;
    }

    public boolean isWaitingFor(UUID token) {
        return token != null && token.equals(pendingJobToken);
    }

    public void requireActive() {
        if (status != RoadmapStatus.ACTIVE) {
            throw new ConflictException("ROADMAP_NOT_ACTIVE", "This roadmap is not active");
        }
    }

    public void requireAwaitingFirstPlan() {
        if (status != RoadmapStatus.GENERATING || pendingJobToken == null) {
            throw new ConflictException("ROADMAP_NOT_GENERATING", "This roadmap is not waiting for a first plan");
        }
    }

    public boolean isAdjusting() {
        return status == RoadmapStatus.ACTIVE && pendingJobToken != null;
    }

    public void retryGeneration(UUID token) {
        if (status != RoadmapStatus.FAILED) {
            throw new ConflictException("ROADMAP_NOT_FAILED", "Only a roadmap that could not be made can be retried");
        }
        status = RoadmapStatus.GENERATING;
        failureCode = null;
        pendingJobToken = Objects.requireNonNull(token);
    }

    public void activate(UUID token, String modelName, String promptVersion) {
        requireWaitingFor(token);
        if (status != RoadmapStatus.GENERATING) {
            throw new ConflictException("ROADMAP_NOT_GENERATING", "This roadmap is not waiting for a first plan");
        }
        status = RoadmapStatus.ACTIVE;
        this.modelName = modelName;
        this.promptVersion = promptVersion;
        clearPending();
    }

    public boolean giveUp(UUID token, String code) {
        if (!isWaitingFor(token)) {
            return false;
        }
        if (status == RoadmapStatus.GENERATING) {
            status = RoadmapStatus.FAILED;
        }
        failureCode = code;
        clearPending();
        return true;
    }

    public void requestAdjustment(AdjustmentReason reason, UUID token) {
        if (status != RoadmapStatus.ACTIVE) {
            throw new ConflictException("ROADMAP_NOT_ADJUSTABLE", "Only an active roadmap can be adjusted");
        }
        if (pendingJobToken != null) {
            throw new ConflictException("ROADMAP_ADJUSTMENT_IN_PROGRESS", "The roadmap is already being adjusted");
        }
        pendingReason = Objects.requireNonNull(reason);
        pendingJobToken = Objects.requireNonNull(token);
        failureCode = null;
    }

    /** An adjustment that cannot be asked for now; only noted, so it is not asked again the same day. */
    public void refuseAdjustment(String code) {
        failureCode = Objects.requireNonNull(code);
    }

    public void cancelAdjustment() {
        if (isAdjusting()) {
            clearPending();
        }
    }

    public void applyAdjustment(UUID token, String modelName, String promptVersion) {
        requireWaitingFor(token);
        if (status != RoadmapStatus.ACTIVE) {
            throw new ConflictException("ROADMAP_NOT_ADJUSTABLE", "Only an active roadmap can be adjusted");
        }
        this.modelName = modelName;
        this.promptVersion = promptVersion;
        clearPending();
    }

    public void changeGoal(BigDecimal targetScore, CefrLevel targetLevel, LocalDate targetDate, Integer dailyMinutes) {
        requireOpen();
        if (goalType == RoadmapGoalType.CERTIFICATE) {
            this.targetScore = Objects.requireNonNull(targetScore);
        } else {
            if (targetLevel == null || !targetLevel.isAbove(startLevel)) {
                throw new BadRequestException("ROADMAP_TARGET_NOT_ABOVE_START",
                        "The target level must be above the starting level");
            }
            this.targetLevel = targetLevel;
        }
        this.targetDate = targetDate;
        this.dailyMinutes = dailyMinutes;
    }

    public void complete(RoadmapMilestone finalMilestone, Instant now) {
        if (status != RoadmapStatus.ACTIVE) {
            throw new ConflictException("ROADMAP_NOT_ADJUSTABLE", "Only an active roadmap can be completed");
        }
        if (finalMilestone == null || finalMilestone.getStatus() != MilestoneStatus.PASSED) {
            throw new ConflictException("ROADMAP_FINAL_MILESTONE_PENDING",
                    "A roadmap is complete only when its last milestone is passed");
        }
        status = RoadmapStatus.COMPLETED;
        completedAt = now;
        clearPending();
    }

    public void supersede(Instant now) {
        requireOpen();
        status = RoadmapStatus.SUPERSEDED;
        completedAt = now;
        clearPending();
    }

    public void abandon(Instant now) {
        requireOpen();
        status = RoadmapStatus.ABANDONED;
        completedAt = now;
        clearPending();
    }

    private void requireOpen() {
        if (!status.isOpen()) {
            throw new ConflictException("ROADMAP_CLOSED", "This roadmap is finished and can no longer change");
        }
    }

    private void requireWaitingFor(UUID token) {
        if (!isWaitingFor(token)) {
            throw new ConflictException("ROADMAP_RESULT_STALE", "This result is for a request that was replaced");
        }
    }

    private void clearPending() {
        pendingJobToken = null;
        pendingReason = null;
    }
}
