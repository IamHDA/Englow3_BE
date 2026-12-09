package com.englow3.progress.dto.response;

import java.util.List;
import java.util.UUID;

import com.englow3.progress.dto.result.DailyPathResult;
import com.englow3.progress.entity.DailyQuestKind;
import com.englow3.progress.entity.DailyTaskKind;
import com.englow3.progress.entity.DailyTaskStatus;
import io.swagger.v3.oas.annotations.media.Schema;

public record DailyPathResponse(int streakDays, long totalXp, int level, long xpIntoLevel, long levelCostXp,
        List<DailyTaskResponse> tasks, List<DailyQuestResponse> quests, String roadmapStageTitle) {

    public static DailyPathResponse from(DailyPathResult result) {
        return new DailyPathResponse(result.streakDays(), result.totalXp(), result.level(), result.xpIntoLevel(),
                result.levelCostXp(),
                result.nodes().stream()
                        .map(node -> new DailyTaskResponse(node.kind(), node.status(), node.targetId(), node.partId(),
                                node.title(), node.order(), node.unitsRemaining(), node.unitsDoneToday(),
                                node.completionPercent(), node.xpReward()))
                        .toList(),
                result.quests().stream().map(quest -> new DailyQuestResponse(quest.kind(), quest.progress(),
                        quest.target(), quest.completed())).toList(),
                result.roadmapStageTitle());
    }

    public record DailyTaskResponse(DailyTaskKind kind, DailyTaskStatus status, UUID targetId,
            @Schema(nullable = true) UUID partId, String title, int order, long unitsRemaining, long unitsDoneToday,
            @Schema(nullable = true) Integer completionPercent, long xpReward) {
    }

    public record DailyQuestResponse(DailyQuestKind kind, long progress, long target, boolean completed) {
    }
}
