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

@Service
@RequiredArgsConstructor
public class RoadmapResultSync {

    static final Duration SWEEP_WINDOW = Duration.ofDays(14);

    private final LearningRoadmapRepository roadmapRepo;
    private final LevelCheckRecorder levelCheckRecorder;
    private final RoadmapProgression progression;
    private final ScoredExamAttemptReader sittings;
    private final Clock clock;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void examSittingScored(UUID userId, UUID examAttemptId) {
        levelCheckRecorder.record(userId, examAttemptId);
        roadmapRepo.findOpen(userId).filter(roadmap -> roadmap.getStatus() == RoadmapStatus.ACTIVE)
                .ifPresent(progression::recordLatestMockSitting);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void refreshLevelCheck(UUID userId, UUID examAttemptId) {
        levelCheckRecorder.record(userId, examAttemptId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void refreshRoadmap(UUID roadmapId) {
        roadmapRepo.findById(roadmapId).filter(roadmap -> roadmap.getStatus() == RoadmapStatus.ACTIVE)
                .ifPresent(progression::recordLatestMockSitting);
    }

    @Transactional(readOnly = true)
    public List<SittingRef> recentLevelCheckSittings(int page, int size) {
        return sittings.scoredFullSince(LevelCheckRecorder.LEVEL_CHECK_PAPER, clock.instant().minus(SWEEP_WINDOW), page,
                size);
    }

    @Transactional(readOnly = true)
    public List<UUID> activeRoadmapIds(int page, int size) {
        return roadmapRepo.findActiveIds(PageRequest.of(page, size));
    }
}
