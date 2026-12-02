package com.englow3.roadmap.service;

import java.util.List;
import java.util.UUID;

import com.englow3.exam.api.ScoredExamAttemptReader.SittingRef;

/**
 * Applies new results to level checks and roadmaps without anyone having to open a page. Called when the exam module
 * announces a scored sitting, and by the periodic sweep that catches anything an announcement missed (the process
 * stopped between commit and delivery, a listener failed).
 * <p>
 * Each method runs in a transaction of its own: it is called after the scoring transaction has committed, and one
 * learner's failure must not undo another's update in the same sweep.
 */
public interface RoadmapResultSync {

    /** A full sitting was scored: it may be the learner's level check, and a mock milestone may move on. */
    void examSittingScored(UUID userId, UUID examAttemptId);

    /** The sweep's look at a scored level-check sitting; the same as the level-check half of a scoring announcement. */
    void refreshLevelCheck(UUID userId, UUID examAttemptId);

    void refreshRoadmap(UUID roadmapId);

    /** A page of level-check sittings scored recently enough to be worth looking at again, oldest first. */
    List<SittingRef> recentLevelCheckSittings(int page, int size);

    /** A page of active roadmaps, oldest first. */
    List<UUID> activeRoadmapIds(int page, int size);
}
