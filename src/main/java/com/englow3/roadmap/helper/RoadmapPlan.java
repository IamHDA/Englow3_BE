package com.englow3.roadmap.helper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.entity.RoadmapContentKind;
import com.englow3.roadmap.entity.RoadmapGoalType;

public final class RoadmapPlan {

    private RoadmapPlan() {
    }

    public record Candidate(RoadmapContentKind kind, UUID id, String title, CefrLevel level, String skill,
            int estimatedMinutes) {
    }

    public record MockPaper(UUID id, String title, String variant) {
    }

    public record Context(RoadmapGoalType goalType, CefrLevel startLevel, CefrLevel targetLevel,
            String targetCertificate, BigDecimal targetScore, BigDecimal minimumScore, LocalDate today,
            LocalDate targetDate, int dailyMinutes, int firstOrderNo, List<Candidate> candidates,
            List<MockPaper> mockPapers) {
    }

    public record ProposedItem(RoadmapContentKind kind, UUID contentId, String title, String skill, boolean required,
            int targetPercent, int plannedWeek, int estimatedMinutes) {
    }

    public record ProposedMilestone(UUID examId, BigDecimal requiredScore, CefrLevel requiredLevel) {
    }

    public record ProposedStage(String title, String summary, CefrLevel fromLevel, CefrLevel toLevel,
            List<String> focusSkills, LocalDate plannedStart, LocalDate plannedEnd, List<ProposedItem> items,
            ProposedMilestone milestone) {
    }
}
