package com.englow3.roadmap.service;

import java.time.Clock;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.englow3.exam.api.ScoredExamAttemptReader;
import com.englow3.roadmap.helper.LevelCheckReading;
import com.englow3.roadmap.query.LevelBandQuery;
import com.englow3.user.api.PlacementRecorder;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class LevelCheckRecorder {

    static final String LEVEL_CHECK_PAPER = "LEVEL_CHECK";

    private final ScoredExamAttemptReader sittings;
    private final LevelBandQuery bands;
    private final PlacementRecorder placementRecorder;
    private final RoadmapProgression progression;
    private final Clock clock;

    public void record(UUID userId, UUID examAttemptId) {
        sittings.read(examAttemptId, userId)
                .filter(sitting -> LEVEL_CHECK_PAPER.equals(sitting.examType()) && sitting.scored() && sitting.full())
                .ifPresent(sitting -> {
                    var level = LevelCheckReading
                            .of(sitting.sections(), true,
                                    bands.asOf(sitting.scoredAt() == null ? clock.instant() : sitting.scoredAt()))
                            .resultLevel();
                    if (level == null) {
                        return;
                    }
                    placementRecorder.recordLevelCheck(userId, sitting.attemptId(), level.name(), sitting.startedAt());
                    progression.recordLevelCheck(userId, sitting.attemptId(), sitting.startedAt(), level);
                });
    }
}
