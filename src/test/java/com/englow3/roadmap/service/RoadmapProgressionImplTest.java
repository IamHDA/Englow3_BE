package com.englow3.roadmap.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;

import com.englow3.exam.api.ScoredExamAttemptReader;
import com.englow3.exam.api.ScoredExamAttemptReader.Sitting;
import com.englow3.roadmap.entity.AdjustmentReason;
import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.entity.LearningRoadmap;
import com.englow3.roadmap.entity.MilestoneKind;
import com.englow3.roadmap.entity.MilestoneStatus;
import com.englow3.roadmap.entity.RoadmapMilestone;
import com.englow3.roadmap.entity.RoadmapStage;
import com.englow3.roadmap.entity.RoadmapStageStatus;
import com.englow3.roadmap.entity.RoadmapStatus;
import com.englow3.roadmap.repository.LearningRoadmapRepository;
import com.englow3.roadmap.repository.RoadmapAdjustmentRepository;
import com.englow3.roadmap.repository.RoadmapMilestoneRepository;
import com.englow3.roadmap.repository.RoadmapStageRepository;
import com.englow3.shared.time.StudyCalendar;

import jakarta.persistence.EntityManager;

/**
 * An IELTS mock milestone moves on like any certificate's: the latest scored full sitting's converted score. A
 * level-check milestone takes a level-check sitting begun since its stage opened, once.
 */
class RoadmapProgressionImplTest {

    private static final Instant NOW = Instant.parse("2026-12-02T03:00:00Z");

    private final LearningRoadmapRepository roadmapRepo = mock(LearningRoadmapRepository.class);
    private final RoadmapStageRepository stageRepo = mock(RoadmapStageRepository.class);
    private final RoadmapMilestoneRepository milestoneRepo = mock(RoadmapMilestoneRepository.class);
    private final RoadmapAdjustmentRepository adjustmentRepo = mock(RoadmapAdjustmentRepository.class);
    private final RoadmapPlanner planner = mock(RoadmapPlanner.class);
    private final ScoredExamAttemptReader sittings = mock(ScoredExamAttemptReader.class);
    private final EntityManager entityManager = mock(EntityManager.class);
    private final RoadmapProgression progression = new RoadmapProgression(roadmapRepo, stageRepo, milestoneRepo,
            adjustmentRepo, planner, sittings, Clock.fixed(NOW, ZoneOffset.UTC), mock(StudyCalendar.class),
            entityManager);

    private final UUID learner = UUID.randomUUID();
    private final UUID paper = UUID.randomUUID();
    private LearningRoadmap roadmap;
    private RoadmapStage stage;

    @BeforeEach
    void setUp() {
        UUID token = UUID.randomUUID();
        roadmap = LearningRoadmap.forCertificate(UUID.randomUUID(), learner, "IELTS", new BigDecimal("6.5"), null,
                CefrLevel.B1, null, 60, token);
        roadmap.activate(token, "stub", "v");
        stage = RoadmapStage.plan(UUID.randomUUID(), roadmap.getId(), 1, "Stage 1", "", CefrLevel.B1, CefrLevel.B2,
                "READING", LocalDate.parse("2026-12-02"), LocalDate.parse("2027-01-15"), true);
        ReflectionTestUtils.setField(stage, "createdAt", NOW.minusSeconds(3600));
        when(stageRepo.findFirstByRoadmapIdAndStatus(roadmap.getId(), RoadmapStageStatus.CURRENT))
                .thenReturn(Optional.of(stage));
        when(stageRepo.findById(stage.getId())).thenReturn(Optional.of(stage));
        when(stageRepo.findByRoadmapIdOrderByOrderNoAscCreatedAtAsc(roadmap.getId())).thenReturn(List.of(stage));
        when(roadmapRepo.findByIdForUpdate(roadmap.getId())).thenReturn(Optional.of(roadmap));
    }

    private RoadmapMilestone ieltsMilestone() {
        RoadmapMilestone milestone = RoadmapMilestone.mockExam(UUID.randomUUID(), stage.getId(), paper,
                new BigDecimal("6.5"));
        when(milestoneRepo.findByStageId(stage.getId())).thenReturn(Optional.of(milestone));
        when(milestoneRepo.findById(milestone.getId())).thenReturn(Optional.of(milestone));
        when(milestoneRepo.findByIdForUpdate(milestone.getId())).thenReturn(Optional.of(milestone));
        return milestone;
    }

    /** A scored sitting of the four-section paper, as the exam module reports it: the overall band is the score. */
    private Sitting scored(UUID attempt, String band) {
        return new Sitting(attempt, paper, "MOCK", "IELTS", "ACADEMIC", true, true, new BigDecimal("70"),
                band == null ? null : new BigDecimal(band), NOW, List.of(), NOW.minusSeconds(600), "SCORED");
    }

    @Test
    void passesOnTheOverallBandOfTheLatestScoredAttemptAndFinishesTheLastStage() {
        RoadmapMilestone milestone = ieltsMilestone();
        UUID attempt = UUID.randomUUID();
        when(sittings.latestFullSitting(paper, learner, NOW.minusSeconds(3600)))
                .thenReturn(Optional.of(scored(attempt, "7.0")));

        var recorded = progression.recordLatestMockSitting(roadmap);

        assertThat(recorded).isPresent();
        assertThat(milestone.getStatus()).isEqualTo(MilestoneStatus.PASSED);
        assertThat(milestone.getResultScore()).isEqualByComparingTo("7.0");
        assertThat(milestone.getResultExamAttemptId()).isEqualTo(attempt);
        assertThat(stage.getStatus()).isEqualTo(RoadmapStageStatus.PASSED);
        assertThat(roadmap.getStatus()).isEqualTo(RoadmapStatus.COMPLETED);
    }

    @Test
    void failsBelowTheRequiredBandAndAsksForAReplan() {
        RoadmapMilestone milestone = ieltsMilestone();
        when(sittings.latestFullSitting(paper, learner, NOW.minusSeconds(3600)))
                .thenReturn(Optional.of(scored(UUID.randomUUID(), "6.0")));

        progression.recordLatestMockSitting(roadmap);

        assertThat(milestone.getStatus()).isEqualTo(MilestoneStatus.FAILED);
        assertThat(milestone.getResultScore()).isEqualByComparingTo("6.0");
        assertThat(stage.getStatus()).isEqualTo(RoadmapStageStatus.CURRENT);
        verify(planner).tryRequestAdjustment(roadmap, AdjustmentReason.MILESTONE_FAILED);
    }

    @Test
    void ignoresAnAttemptWithoutAnOverallBandYet() {
        RoadmapMilestone milestone = ieltsMilestone();
        when(sittings.latestFullSitting(paper, learner, NOW.minusSeconds(3600)))
                .thenReturn(Optional.of(scored(UUID.randomUUID(), null)));

        assertThat(progression.recordLatestMockSitting(roadmap)).isEmpty();
        assertThat(milestone.getStatus()).isEqualTo(MilestoneStatus.PENDING);
    }

    @Test
    void doesNotCountAnAttemptThatAlreadyPassedAMilestoneOfThisRoadmap() {
        RoadmapMilestone milestone = ieltsMilestone();
        UUID attempt = UUID.randomUUID();
        when(sittings.latestFullSitting(paper, learner, NOW.minusSeconds(3600)))
                .thenReturn(Optional.of(scored(attempt, "8.0")));
        when(milestoneRepo.wasUsedInPassedMilestone(roadmap.getId(), attempt)).thenReturn(true);

        assertThat(progression.recordLatestMockSitting(roadmap)).isEmpty();
        assertThat(milestone.getStatus()).isEqualTo(MilestoneStatus.PENDING);
    }

    /** Another transaction recorded the sitting while this one waited on the lock: the re-read row says so. */
    @Test
    void aSittingRecordedWhileWaitingOnTheLockIsNotRecordedAgain() {
        RoadmapMilestone milestone = ieltsMilestone();
        UUID attempt = UUID.randomUUID();
        when(sittings.latestFullSitting(paper, learner, NOW.minusSeconds(3600)))
                .thenReturn(Optional.of(scored(attempt, "6.0")));
        doAnswer(refresh -> {
            ReflectionTestUtils.setField(milestone, "resultExamAttemptId", attempt);
            return null;
        }).when(entityManager).refresh(milestone);

        assertThat(progression.recordLatestMockSitting(roadmap)).isEmpty();

        assertThat(milestone.getAttemptCount()).isZero();
        verify(entityManager).refresh(roadmap);
        verify(entityManager).refresh(stage);
        verifyNoInteractions(planner);
    }

    /** A pre-D-EXAM-1 row names a full test: no paper to look for, nothing to record, no failure. */
    @Test
    void skipsAMilestoneFromBeforeThePaperChange() {
        RoadmapMilestone legacy = BeanUtils.instantiateClass(RoadmapMilestone.class);
        ReflectionTestUtils.setField(legacy, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(legacy, "stageId", stage.getId());
        ReflectionTestUtils.setField(legacy, "kind", MilestoneKind.CERTIFICATE_MOCK);
        ReflectionTestUtils.setField(legacy, "status", MilestoneStatus.PENDING);
        ReflectionTestUtils.setField(legacy, "requiredScore", new BigDecimal("6.5"));
        when(milestoneRepo.findByStageId(stage.getId())).thenReturn(Optional.of(legacy));

        assertThat(progression.recordLatestMockSitting(roadmap)).isEmpty();

        verifyNoInteractions(sittings);
        verify(milestoneRepo, never()).findByIdForUpdate(any());
        assertThat(legacy.getStatus()).isEqualTo(MilestoneStatus.PENDING);
    }

    private RoadmapMilestone levelCheckMilestone() {
        RoadmapMilestone milestone = RoadmapMilestone.levelCheck(UUID.randomUUID(), stage.getId(), CefrLevel.B1);
        when(roadmapRepo.findOpen(learner)).thenReturn(Optional.of(roadmap));
        when(milestoneRepo.findByStageId(stage.getId())).thenReturn(Optional.of(milestone));
        when(milestoneRepo.findById(milestone.getId())).thenReturn(Optional.of(milestone));
        when(milestoneRepo.findByIdForUpdate(milestone.getId())).thenReturn(Optional.of(milestone));
        return milestone;
    }

    @Test
    void aLevelCheckBegunAfterTheStageOpenedPassesItsMilestoneAtTheRequiredBand() {
        RoadmapMilestone milestone = levelCheckMilestone();
        UUID attempt = UUID.randomUUID();

        var recorded = progression.recordLevelCheck(learner, attempt, NOW.minusSeconds(60), CefrLevel.B2);

        assertThat(recorded).isPresent();
        assertThat(milestone.getStatus()).isEqualTo(MilestoneStatus.PASSED);
        assertThat(milestone.getResultLevel()).isEqualTo(CefrLevel.B2);
        assertThat(milestone.getResultExamAttemptId()).isEqualTo(attempt);
        assertThat(stage.getStatus()).isEqualTo(RoadmapStageStatus.PASSED);
    }

    @Test
    void aLevelCheckBelowTheRequiredBandFailsTheMilestoneAndAsksForAReplan() {
        RoadmapMilestone milestone = levelCheckMilestone();

        progression.recordLevelCheck(learner, UUID.randomUUID(), NOW.minusSeconds(60), CefrLevel.A2);

        assertThat(milestone.getStatus()).isEqualTo(MilestoneStatus.FAILED);
        verify(planner).tryRequestAdjustment(roadmap, AdjustmentReason.MILESTONE_FAILED);
    }

    @Test
    void aLevelCheckBegunBeforeTheStageOpenedIsNotTheMilestonesResult() {
        RoadmapMilestone milestone = levelCheckMilestone();

        // The stage opened an hour before NOW.
        assertThat(progression.recordLevelCheck(learner, UUID.randomUUID(), NOW.minusSeconds(3601), CefrLevel.C1))
                .isEmpty();

        assertThat(milestone.getStatus()).isEqualTo(MilestoneStatus.PENDING);
        verify(milestoneRepo, never()).findByIdForUpdate(any());
    }

    @Test
    void theSameLevelCheckIsNotRecordedTwice() {
        RoadmapMilestone milestone = levelCheckMilestone();
        UUID attempt = UUID.randomUUID();
        progression.recordLevelCheck(learner, attempt, NOW.minusSeconds(60), CefrLevel.A2);

        assertThat(progression.recordLevelCheck(learner, attempt, NOW.minusSeconds(60), CefrLevel.A2)).isEmpty();

        assertThat(milestone.getAttemptCount()).isEqualTo(1);
        verify(planner).tryRequestAdjustment(roadmap, AdjustmentReason.MILESTONE_FAILED);
    }

    /** The sweeper replays every recent sitting, oldest first: only one newer than the recorded result counts. */
    @Test
    void replayedLevelChecksAreNotRecordedAgain() {
        RoadmapMilestone milestone = levelCheckMilestone();
        UUID older = UUID.randomUUID();
        UUID newer = UUID.randomUUID();
        when(sittings.read(older, learner)).thenReturn(Optional.of(levelCheck(older, NOW.minusSeconds(120))));
        when(sittings.read(newer, learner)).thenReturn(Optional.of(levelCheck(newer, NOW.minusSeconds(60))));

        for (int sweep = 0; sweep < 2; sweep++) {
            progression.recordLevelCheck(learner, older, NOW.minusSeconds(120), CefrLevel.A2);
            progression.recordLevelCheck(learner, newer, NOW.minusSeconds(60), CefrLevel.A2);
        }

        assertThat(milestone.getAttemptCount()).isEqualTo(2);
        assertThat(milestone.getResultExamAttemptId()).isEqualTo(newer);
        verify(planner, times(2)).tryRequestAdjustment(roadmap, AdjustmentReason.MILESTONE_FAILED);
    }

    private Sitting levelCheck(UUID attempt, Instant startedAt) {
        return new Sitting(attempt, paper, "LEVEL_CHECK", null, null, true, true, new BigDecimal("50"), null, NOW,
                List.of(), startedAt, "SCORED");
    }

    @Test
    void aMockMilestoneIsNotAnsweredByALevelCheck() {
        RoadmapMilestone milestone = ieltsMilestone();
        when(roadmapRepo.findOpen(learner)).thenReturn(Optional.of(roadmap));

        assertThat(progression.recordLevelCheck(learner, UUID.randomUUID(), NOW.minusSeconds(60), CefrLevel.C2))
                .isEmpty();
        assertThat(milestone.getStatus()).isEqualTo(MilestoneStatus.PENDING);
    }

    @Test
    void aLearnerWithoutAnActiveRoadmapHasNoMilestoneToSettle() {
        when(roadmapRepo.findOpen(learner)).thenReturn(Optional.empty());

        assertThat(progression.recordLevelCheck(learner, UUID.randomUUID(), NOW, CefrLevel.B2)).isEmpty();
    }
}
