package com.englow3.roadmap.service;

import java.time.Clock;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.englow3.exam.api.ScoredExamAttemptReader;
import com.englow3.roadmap.helper.LevelCheckReading;
import com.englow3.roadmap.query.LevelBandQuery;
import com.englow3.user.api.PlacementRecorder;

import lombok.RequiredArgsConstructor;

/**
 * Takes a learner's level check into account once its sitting is scored: the level goes on the learner's profile and,
 * when the current stage has a level-check milestone the sitting began after, onto the milestone. Safe to repeat for
 * the same sitting. Joins the caller's transaction.
 */
@Service
@RequiredArgsConstructor
public class LevelCheckRecorder {

    static final String LEVEL_CHECK_PAPER = "LEVEL_CHECK";

    private final ScoredExamAttemptReader sittings;
    private final LevelBandQuery bands;
    private final PlacementRecorder placementRecorder;
    private final RoadmapProgression progression;
    private final Clock clock;

    /** A sitting that is not a scored full sitting of a LEVEL_CHECK paper, or is not the learner's, is ignored. */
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
                    // The learner's level is what they were last measured at, whichever test measured it. The profile
                    // and the milestone each take a sitting once, so a repeat changes nothing.
                    placementRecorder.recordLevelCheck(userId, sitting.attemptId(), level.name(), sitting.startedAt());
                    progression.recordLevelCheck(userId, sitting.attemptId(), sitting.startedAt(), level);
                });
    }
}
