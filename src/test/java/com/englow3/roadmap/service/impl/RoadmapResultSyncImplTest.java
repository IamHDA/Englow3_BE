package com.englow3.roadmap.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.exam.api.ScoredExamAttemptReader;
import com.englow3.exam.api.ScoredExamAttemptReader.SittingRef;
import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.entity.LearningRoadmap;
import com.englow3.roadmap.repository.LearningRoadmapRepository;
import com.englow3.roadmap.service.LevelCheckRecorder;
import com.englow3.roadmap.service.RoadmapProgression;

class RoadmapResultSyncImplTest {

    private static final Instant NOW = Instant.parse("2026-12-02T03:00:00Z");

    private final LearningRoadmapRepository roadmapRepo = mock(LearningRoadmapRepository.class);
    private final LevelCheckRecorder recorder = mock(LevelCheckRecorder.class);
    private final RoadmapProgression progression = mock(RoadmapProgression.class);
    private final ScoredExamAttemptReader sittings = mock(ScoredExamAttemptReader.class);
    private final RoadmapResultSyncImpl sync = new RoadmapResultSyncImpl(roadmapRepo, recorder, progression, sittings,
            Clock.fixed(NOW, ZoneOffset.UTC));

    private final UUID learner = UUID.randomUUID();
    private final UUID attempt = UUID.randomUUID();

    @Test
    void aScoredSittingIsOfferedToTheLevelCheckAndToTheMockMilestone() {
        UUID token = UUID.randomUUID();
        LearningRoadmap roadmap = LearningRoadmap.forCertificate(UUID.randomUUID(), learner, "IELTS",
                new BigDecimal("6.5"), null, CefrLevel.B1, null, 60, token);
        roadmap.activate(token, "stub", "v");
        when(roadmapRepo.findOpen(learner)).thenReturn(Optional.of(roadmap));

        sync.examSittingScored(learner, attempt);

        var order = inOrder(recorder, progression);
        order.verify(recorder).record(learner, attempt);
        order.verify(progression).recordLatestMockSitting(roadmap);
    }

    @Test
    void theSweepOnlyLooksAtLevelCheckSittingsScoredWithinItsWindow() {
        SittingRef ref = new SittingRef(attempt, learner);
        when(sittings.scoredFullSince("LEVEL_CHECK", NOW.minus(RoadmapResultSyncImpl.SWEEP_WINDOW), 0, 200))
                .thenReturn(List.of(ref));

        assertThat(sync.recentLevelCheckSittings(0, 200)).containsExactly(ref);
        sync.refreshLevelCheck(learner, attempt);

        verify(recorder).record(learner, attempt);
        verify(progression, never()).recordLatestMockSitting(any());
    }
}
