package com.englow3.roadmap.service;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.exam.api.ScoredExamAttemptReader;
import com.englow3.exam.api.ScoredExamAttemptReader.SittingRef;
import com.englow3.roadmap.entity.RoadmapStatus;
import com.englow3.roadmap.repository.LearningRoadmapRepository;

import lombok.RequiredArgsConstructor;

/**
 * Applies new results to level checks and roadmaps without anyone having to open a page. Called when the exam module
 * announces a scored sitting, and by the periodic sweep that catches anything an announcement missed (the process
 * stopped between commit and delivery, a listener failed).
 * <p>
 * Each method runs in a transaction of its own: it is called after the scoring transaction has committed, and one
 * learner's failure must not undo another's update in the same sweep.
 */
@Service
@RequiredArgsConstructor
public class RoadmapResultSync {

    /** A level-check sitting scored longer ago than this is left alone by the sweep. */
    static final Duration SWEEP_WINDOW = Duration.ofDays(14);

    private final LearningRoadmapRepository roadmapRepo;
    private final LevelCheckRecorder levelCheckRecorder;
    private final RoadmapProgression progression;
    private final ScoredExamAttemptReader sittings;
    private final Clock clock;

    /** A full sitting was scored: it may be the learner's level check, and a mock milestone may move on. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void examSittingScored(UUID userId, UUID examAttemptId) {
        levelCheckRecorder.record(userId, examAttemptId);
        roadmapRepo.findOpen(userId).filter(roadmap -> roadmap.getStatus() == RoadmapStatus.ACTIVE)
                .ifPresent(progression::recordLatestMockSitting);
    }

    /** The sweep's look at a scored level-check sitting; the same as the level-check half of a scoring announcement. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void refreshLevelCheck(UUID userId, UUID examAttemptId) {
        levelCheckRecorder.record(userId, examAttemptId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void refreshRoadmap(UUID roadmapId) {
        roadmapRepo.findById(roadmapId).filter(roadmap -> roadmap.getStatus() == RoadmapStatus.ACTIVE)
                .ifPresent(progression::catchUp);
    }

    /** A page of level-check sittings scored recently enough to be worth looking at again, oldest first. */
    @Transactional(readOnly = true)
    public List<SittingRef> recentLevelCheckSittings(int page, int size) {
        return sittings.scoredFullSince(LevelCheckRecorder.LEVEL_CHECK_PAPER, clock.instant().minus(SWEEP_WINDOW), page,
                size);
    }

    /** A page of active roadmaps, oldest first. */
    @Transactional(readOnly = true)
    public List<UUID> activeRoadmapIds(int page, int size) {
        return roadmapRepo.findActiveIds(PageRequest.of(page, size));
    }
}
