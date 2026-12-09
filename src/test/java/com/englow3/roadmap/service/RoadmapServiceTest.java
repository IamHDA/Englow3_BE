package com.englow3.roadmap.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.englow3.exam.api.ScoredExamAttemptReader;
import com.englow3.roadmap.entity.AdjustmentReason;
import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.entity.LearningRoadmap;
import com.englow3.roadmap.entity.RoadmapStage;
import com.englow3.roadmap.entity.RoadmapStageStatus;
import com.englow3.roadmap.query.ContentCatalogueQuery;
import com.englow3.roadmap.query.ItemProgressQuery;
import com.englow3.roadmap.repository.LearningRoadmapRepository;
import com.englow3.roadmap.repository.RoadmapAdjustmentRepository;
import com.englow3.roadmap.repository.RoadmapItemRepository;
import com.englow3.roadmap.repository.RoadmapMilestoneRepository;
import com.englow3.roadmap.repository.RoadmapStageRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.time.StudyCalendar;
import com.englow3.user.api.LearnerGoalReader;
import com.englow3.user.api.LearnerGoalReader.Goal;
import com.englow3.user.api.UserDirectory;

import jakarta.persistence.EntityManager;

/**
 * Asking for a roadmap again re-reads the open one under its lock, asks again for a changed goal whose adjustment
 * failed, and refuses a level goal the learner has already passed.
 */
class RoadmapServiceTest {

    private static final LocalDate TARGET_DATE = LocalDate.parse("2027-06-01");

    private final LearningRoadmapRepository roadmapRepo = mock(LearningRoadmapRepository.class);
    private final RoadmapStageRepository stageRepo = mock(RoadmapStageRepository.class);
    private final RoadmapPlanner planner = mock(RoadmapPlanner.class);
    private final LearnerGoalReader goalReader = mock(LearnerGoalReader.class);
    private final UserDirectory userDirectory = mock(UserDirectory.class);
    private final EntityManager entityManager = mock(EntityManager.class);
    private final RoadmapService service = new RoadmapService(roadmapRepo, stageRepo,
            mock(RoadmapItemRepository.class), mock(RoadmapMilestoneRepository.class),
            mock(RoadmapAdjustmentRepository.class), planner, mock(RoadmapProgression.class),
            mock(ItemProgressQuery.class), mock(ContentCatalogueQuery.class), goalReader,
            mock(ScoredExamAttemptReader.class), userDirectory, mock(StudyCalendar.class), Clock.systemUTC(),
            entityManager);

    private final UUID learner = UUID.randomUUID();
    private LearningRoadmap roadmap;

    @BeforeEach
    void setUp() {
        UUID token = UUID.randomUUID();
        roadmap = LearningRoadmap.forLevel(UUID.randomUUID(), learner, CefrLevel.C1, TARGET_DATE, CefrLevel.A2, 30,
                token);
        roadmap.activate(token, "stub", "v");
        when(userDirectory.requireCurrentUserId()).thenReturn(learner);
        when(roadmapRepo.findOpen(learner)).thenReturn(Optional.of(roadmap));
        when(roadmapRepo.findByIdForUpdate(roadmap.getId())).thenReturn(Optional.of(roadmap));
    }

    @Test
    void theSameGoalKeepsThePlanItReadUnderTheLock() {
        goal("C1");

        service.create();

        verify(entityManager).refresh(roadmap);
        verify(planner, never()).requestAdjustment(any(), any());
    }

    @Test
    void aChangedGoalWhoseAdjustmentFailedIsAskedForAgain() {
        roadmap.refuseAdjustment("ROADMAP_PLAN_INVALID");
        goal("C1");

        service.create();

        verify(planner).requestAdjustment(roadmap, AdjustmentReason.GOAL_CHANGED);
    }

    @Test
    void aLevelAlreadyPassedIsNeverPlannedTowards() {
        RoadmapStage passed = RoadmapStage.plan(UUID.randomUUID(), roadmap.getId(), 1, "Stage 1", "", CefrLevel.A2,
                CefrLevel.B2, "READING", LocalDate.parse("2026-10-01"), LocalDate.parse("2026-11-30"), true);
        ReflectionTestUtils.setField(passed, "status", RoadmapStageStatus.PASSED);
        when(stageRepo.findByRoadmapIdOrderByOrderNoAscCreatedAtAsc(roadmap.getId())).thenReturn(List.of(passed));
        goal("B2");

        assertThatThrownBy(service::create).isInstanceOf(BadRequestException.class).extracting("code")
                .isEqualTo("ROADMAP_TARGET_ALREADY_REACHED");
        verify(planner, never()).requestAdjustment(any(), any());
    }

    private void goal(String targetLevel) {
        when(goalReader.read(learner)).thenReturn(Optional.of(new Goal(learner, "A2", false, null, null, null,
                targetLevel, TARGET_DATE, 30, List.of(), null, List.of())));
    }
}
