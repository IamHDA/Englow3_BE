package com.englow3.progress.dto.result;

import java.util.List;

import com.englow3.progress.helper.DailyPlan;
import com.englow3.progress.helper.DailyQuests;

public record DailyPathResult(int streakDays, long totalXp, int level, long xpIntoLevel, long levelCostXp,
        List<DailyPlan.Node> nodes, List<DailyQuests.Quest> quests, String roadmapStageTitle) {
}
