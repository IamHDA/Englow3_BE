package com.englow3.roadmap.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RoadmapTodayReader {

    Optional<TodayPlan> today(UUID userId);

    record TodayPlan(UUID roadmapId, String stageTitle, int stageOrder, List<TodayItem> items,
            TodayMilestone milestone) {
    }

    record TodayItem(String kind, UUID contentId, UUID examId, String title, String skill, int percentDone,
            int targetPercent) {
    }

    record TodayMilestone(UUID milestoneId, String kind, UUID examId) {
    }
}
