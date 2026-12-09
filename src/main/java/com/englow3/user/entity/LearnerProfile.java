package com.englow3.user.entity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Instant;
import java.util.UUID;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import java.util.Objects;

@Entity
@Table(name = "learner_profiles")
@Getter
public class LearnerProfile extends BasePersistedEntity {

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "current_level")
    private CertificateLevel currentLevel;

    @Enumerated(EnumType.STRING)
    @Column(name = "target_certificate_type")
    private CertificateType targetCertificateType;

    @Column(name = "current_score")
    private BigDecimal currentScore;

    @Column(name = "target_score")
    private BigDecimal targetScore;

    @Column(name = "target_date")
    private LocalDate targetDate;

    @Column(name = "placement_attempt_id")
    private UUID placementAttemptId;

    @Enumerated(EnumType.STRING)
    @Column(name = "target_level")
    private CertificateLevel targetLevel;

    @Column(name = "daily_study_minutes")
    private Integer dailyStudyMinutes;

    @Column(name = "level_check_attempt_id")
    private UUID levelCheckAttemptId;
    private Instant levelMeasuredAt;
    private boolean levelMeasurementFinal;

    static final int MIN_DAILY_MINUTES = 10;
    static final int MAX_DAILY_MINUTES = 240;

    protected LearnerProfile() {
    }

    public static LearnerProfile forUser(UUID userId) {
        LearnerProfile profile = new LearnerProfile();
        profile.id = UUID.randomUUID();
        profile.userId = userId;
        return profile;
    }

    public void declareCurrentLevel(CertificateLevel level) {
        declareCurrentLevel(level, Instant.EPOCH);
    }

    public void declareCurrentLevel(CertificateLevel level, Instant declaredAt) {
        this.currentLevel = level;
        this.placementAttemptId = null;
        this.levelCheckAttemptId = null;
        this.currentScore = null;
        this.levelMeasuredAt = declaredAt;
        this.levelMeasurementFinal = false;
    }

    public boolean acceptMeasurement(UUID source, Instant measuredAt, boolean finalResult) {
        Objects.requireNonNull(measuredAt, "A measurement needs its original time");
        if (levelMeasuredAt != null) {
            int order = measuredAt.compareTo(levelMeasuredAt);
            if (order < 0)
                return false;
            if (order == 0 && (!source.equals(placementAttemptId) && !source.equals(levelCheckAttemptId)
                    || levelMeasurementFinal && !finalResult))
                return false;
        }
        levelMeasuredAt = measuredAt;
        levelMeasurementFinal = finalResult;
        return true;
    }

    public void recordPlacement(CertificateLevel level, UUID attemptId) {
        this.currentLevel = level;
        this.placementAttemptId = attemptId;
        this.levelCheckAttemptId = null;
    }

    public void recordPlacement(CertificateLevel level, UUID attemptId, BigDecimal score) {
        recordPlacement(level, attemptId);
        this.currentScore = score;
    }

    public void recordLevelCheck(CertificateLevel level, UUID examAttemptId) {
        this.currentLevel = level;
        this.levelCheckAttemptId = examAttemptId;
        this.placementAttemptId = null;
    }

    public void aimAtCertificate(CertificateType certificateType) {
        if (this.targetCertificateType != certificateType) {
            this.currentScore = null;
            this.targetScore = null;
        }
        this.targetCertificateType = certificateType;
    }

    public void setGoal(CertificateType targetCertificateType, BigDecimal currentScore, BigDecimal targetScore,
            LocalDate targetDate, CertificateLevel targetLevel, Integer dailyStudyMinutes) {
        // ------------- [1]. Check the goal is consistent -------------
        if (targetLevel != null && targetScore != null) {
            throw new BadRequestException("GOAL_SCORE_AND_LEVEL",
                    "Aim at a certificate score or at a level, not at both");
        }
        if (targetLevel != null && currentLevel != null && targetLevel.compareTo(currentLevel) <= 0) {
            throw new BadRequestException("TARGET_LEVEL_NOT_ABOVE_CURRENT",
                    "The target level must be higher than the current level");
        }
        if (dailyStudyMinutes != null
                && (dailyStudyMinutes < MIN_DAILY_MINUTES || dailyStudyMinutes > MAX_DAILY_MINUTES)) {
            throw new BadRequestException("DAILY_MINUTES_OUT_OF_RANGE",
                    "Daily study time must be between 10 and 240 minutes");
        }
        // ------------- [2]. Store it -------------
        this.targetCertificateType = targetCertificateType;
        this.currentScore = currentScore;
        this.targetScore = targetScore;
        this.targetDate = targetDate;
        this.targetLevel = targetLevel;
        this.dailyStudyMinutes = dailyStudyMinutes;
    }
}
