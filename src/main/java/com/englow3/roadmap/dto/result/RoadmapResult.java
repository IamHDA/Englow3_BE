package com.englow3.roadmap.dto.result;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.englow3.roadmap.entity.AdjustmentReason;
import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.entity.MilestoneKind;
import com.englow3.roadmap.entity.MilestoneStatus;
import com.englow3.roadmap.entity.RoadmapContentKind;
import com.englow3.roadmap.entity.RoadmapGoalType;
import com.englow3.roadmap.entity.RoadmapSchedule;
import com.englow3.roadmap.entity.RoadmapStageStatus;
import com.englow3.roadmap.entity.RoadmapStatus;

public record RoadmapResult(UUID id, RoadmapStatus status, RoadmapGoalType goalType, String targetCertificate,
        BigDecimal targetScore, CefrLevel targetLevel, LocalDate targetDate, CefrLevel startLevel,
        BigDecimal startScore, Integer dailyMinutes, boolean adjusting, AdjustmentReason pendingReason,
        String failureCode, RoadmapSchedule schedule, Instant createdAt, Instant completedAt, List<Stage> stages,
        List<Adjustment> adjustments) {

    public record Stage(UUID id, int orderNo, String title, String summary, CefrLevel fromLevel, CefrLevel toLevel,
            List<String> focusSkills, LocalDate plannedStart, LocalDate plannedEnd, RoadmapStageStatus status,
            int percentDone, List<Item> items, Milestone milestone) {
    }

    public record Item(UUID id, RoadmapContentKind kind, UUID contentId, UUID examId, String title, String skill,
            boolean required, int targetPercent, int plannedWeek, int estimatedMinutes, int percentDone, boolean done) {
    }

    public record Milestone(UUID id, MilestoneKind kind, UUID examId, BigDecimal requiredScore, CefrLevel requiredLevel,
            MilestoneStatus status, BigDecimal resultScore, CefrLevel resultLevel, int attemptCount, Instant achievedAt,
            boolean ready) {
    }

    public record Adjustment(AdjustmentReason reason, Instant createdAt) {
    }
}
