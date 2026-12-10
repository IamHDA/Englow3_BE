package com.englow3.roadmap.service;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.englow3.roadmap.entity.AdjustmentReason;
import com.englow3.exam.api.ScoredExamAttemptReader;
import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.entity.LearningRoadmap;
import com.englow3.roadmap.entity.MilestoneKind;
import com.englow3.roadmap.entity.MilestoneStatus;
import com.englow3.roadmap.entity.RoadmapAdjustment;
import com.englow3.roadmap.entity.RoadmapMilestone;
import com.englow3.roadmap.entity.RoadmapStage;
import com.englow3.roadmap.entity.RoadmapStageStatus;
import com.englow3.roadmap.entity.RoadmapStatus;
import com.englow3.roadmap.repository.LearningRoadmapRepository;
import com.englow3.roadmap.repository.RoadmapAdjustmentRepository;
import com.englow3.roadmap.repository.RoadmapMilestoneRepository;
import com.englow3.roadmap.repository.RoadmapStageRepository;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.time.StudyCalendar;

import jakarta.persistence.EntityManager;

import lombok.RequiredArgsConstructor;
import java.time.Instant;
import java.time.LocalDate;

@Service
@RequiredArgsConstructor
public class RoadmapProgression {

    public record MilestoneContext(LearningRoadmap roadmap, RoadmapStage stage, RoadmapMilestone milestone) {
    }

    static final int BEHIND_SCHEDULE_DAYS = 7;

    private final LearningRoadmapRepository roadmapRepo;
    private final RoadmapStageRepository stageRepo;
    private final RoadmapMilestoneRepository milestoneRepo;
    private final RoadmapAdjustmentRepository adjustmentRepo;
    private final RoadmapPlanner planner;
    private final ScoredExamAttemptReader sittings;
    private final Clock clock;
    private final StudyCalendar calendar;
    private final EntityManager entityManager;

    public MilestoneContext locate(UUID userId, UUID milestoneId) {
        RoadmapMilestone milestone = milestoneRepo.findById(milestoneId).orElseThrow(() -> notFound(milestoneId));
        RoadmapStage stage = stageRepo.findById(milestone.getStageId()).orElseThrow(() -> notFound(milestoneId));
        LearningRoadmap roadmap = roadmapRepo.findByIdForUpdate(stage.getRoadmapId())
                .filter(found -> found.getUserId().equals(userId)).orElseThrow(() -> notFound(milestoneId));
        // A lock query hands back the already-loaded instances unchanged: re-read them under the lock.
        entityManager.refresh(roadmap);
        entityManager.refresh(stage);
        if (roadmap.getStatus() != RoadmapStatus.ACTIVE) {
            throw new ConflictException("ROADMAP_NOT_ACTIVE", "This roadmap is not active");
        }
        if (stage.getStatus() != RoadmapStageStatus.CURRENT) {
            throw new ConflictException("MILESTONE_NOT_CURRENT", "Only the current stage's milestone can be taken");
        }
        RoadmapMilestone locked = milestoneRepo.findByIdForUpdate(milestoneId).orElseThrow(() -> notFound(milestoneId));
        entityManager.refresh(locked);
        return new MilestoneContext(roadmap, stage, locked);
    }

    public Optional<MilestoneContext> find(UUID userId, UUID milestoneId) {
        try {
            return Optional.of(locate(userId, milestoneId));
        } catch (NotFoundException | ConflictException movedOn) {
            return Optional.empty();
        }
    }

    public LearningRoadmap catchUp(LearningRoadmap roadmap) {
        LearningRoadmap current = recordLatestMockSitting(roadmap).map(MilestoneContext::roadmap).orElse(roadmap);
        if (isFarBehind(current)) {
            LearningRoadmap locked = roadmapRepo.findByIdForUpdate(current.getId()).orElseThrow();
            entityManager.refresh(locked);
            if (isFarBehind(locked)) {
                planner.tryRequestAdjustment(locked, AdjustmentReason.BEHIND_SCHEDULE);
            }
            current = locked;
        }
        return current;
    }

    private boolean isFarBehind(LearningRoadmap roadmap) {
        if (roadmap.getStatus() != RoadmapStatus.ACTIVE || roadmap.isAdjusting()) {
            return false;
        }
        if (roadmap.getFailureCode() != null && roadmap.getUpdatedAt() != null
                && !calendar.dayOf(roadmap.getUpdatedAt()).isBefore(calendar.today())) {
            return false;
        }
        LocalDate today = calendar.today();
        return stageRepo.findFirstByRoadmapIdAndStatus(roadmap.getId(), RoadmapStageStatus.CURRENT)
                .map(stage -> stage.getPlannedEnd().plusDays(BEHIND_SCHEDULE_DAYS).isBefore(today)).orElse(false);
    }

    public Optional<MilestoneContext> recordLatestMockSitting(LearningRoadmap roadmap) {
        // ------------- [1]. An active roadmap whose current stage waits on a mock exam -------------
        if (roadmap.getStatus() != RoadmapStatus.ACTIVE) {
            return Optional.empty();
        }
        Optional<RoadmapStage> current = stageRepo.findFirstByRoadmapIdAndStatus(roadmap.getId(),
                RoadmapStageStatus.CURRENT);
        Optional<RoadmapMilestone> milestone = current.flatMap(stage -> milestoneRepo.findByStageId(stage.getId()))
                .filter(found -> found.getKind() == MilestoneKind.CERTIFICATE_MOCK)
                .filter(found -> found.getExamId() != null)
                .filter(found -> found.getStatus() != MilestoneStatus.PASSED);
        if (milestone.isEmpty()) {
            return Optional.empty();
        }
        // ------------- [2]. Its newest full sitting since the stage opened, scored and not yet used -------------
        var sitting = sittings.latestFullSitting(milestone.get().getExamId(), roadmap.getUserId(),
                openedAt(current.get()));
        if (sitting.isEmpty() || sitting.get().attemptId().equals(milestone.get().getResultExamAttemptId())
                || sitting.get().convertedScore() == null) {
            return Optional.empty();
        }
        // ------------- [3]. Not already counted here or for an earlier milestone -------------
        MilestoneContext context = locate(roadmap.getUserId(), milestone.get().getId());
        if (sitting.get().attemptId().equals(context.milestone().getResultExamAttemptId())
                || milestoneRepo.wasUsedInPassedMilestone(roadmap.getId(), sitting.get().attemptId())) {
            return Optional.empty();
        }
        // ------------- [4]. Record it and move the roadmap on -------------
        context.milestone().recordMockSitting(sitting.get().attemptId(), sitting.get().examId(), sitting.get().scored(),
                sitting.get().fullMode(), sitting.get().convertedScore(), clock.instant());
        settle(context);
        return Optional.of(context);
    }

    public Optional<MilestoneContext> recordLevelCheck(UUID userId, UUID examAttemptId, Instant startedAt,
            CefrLevel level) {
        // ------------- [1]. The current stage's level-check milestone, if this sitting is new to it -------------
        Optional<RoadmapStage> current = roadmapRepo.findOpen(userId)
                .filter(roadmap -> roadmap.getStatus() == RoadmapStatus.ACTIVE).flatMap(roadmap -> stageRepo
                        .findFirstByRoadmapIdAndStatus(roadmap.getId(), RoadmapStageStatus.CURRENT));
        Optional<RoadmapMilestone> milestone = current.flatMap(stage -> milestoneRepo.findByStageId(stage.getId()))
                .filter(found -> found.getKind() == MilestoneKind.LEVEL_CHECK)
                .filter(found -> found.getStatus() != MilestoneStatus.PASSED)
                .filter(found -> !examAttemptId.equals(found.getResultExamAttemptId()));
        if (milestone.isEmpty() || startedAt.isBefore(openedAt(current.get()))) {
            return Optional.empty();
        }
        // ------------- [2]. Not already counted here or for an earlier milestone -------------
        Optional<MilestoneContext> located = find(userId, milestone.get().getId());
        if (located.isEmpty() || examAttemptId.equals(located.get().milestone().getResultExamAttemptId())
                || !isNewerThanRecorded(located.get().milestone(), userId, startedAt)
                || milestoneRepo.wasUsedInPassedMilestone(located.get().roadmap().getId(), examAttemptId)) {
            return Optional.empty();
        }
        // ------------- [3]. Record it and move the roadmap on -------------
        located.get().milestone().recordLevelCheck(examAttemptId, level, clock.instant());
        settle(located.get());
        return located;
    }

    // The sweeper replays every recent sitting oldest first: an older one must not overwrite a newer result.
    private boolean isNewerThanRecorded(RoadmapMilestone milestone, UUID userId, Instant startedAt) {
        return milestone.getResultExamAttemptId() == null || sittings.read(milestone.getResultExamAttemptId(), userId)
                .map(recorded -> startedAt.isAfter(recorded.startedAt())).orElse(true);
    }

    public Instant openedAt(RoadmapStage stage) {
        Instant opened = stage.getCreatedAt();
        Optional<Instant> previousPass = stageRepo.findByRoadmapIdOrderByOrderNoAscCreatedAtAsc(stage.getRoadmapId())
                .stream().filter(other -> other.getStatus() == RoadmapStageStatus.PASSED)
                .filter(other -> other.getOrderNo() < stage.getOrderNo()).reduce((first, second) -> second)
                .flatMap(previous -> milestoneRepo.findByStageId(previous.getId()))
                .map(RoadmapMilestone::getAchievedAt);
        return previousPass.filter(passed -> passed.isAfter(opened)).orElse(opened);
    }

    public void settle(MilestoneContext context) {
        // ------------- [1]. A failed milestone asks for an adjusted plan -------------
        LearningRoadmap roadmap = context.roadmap();
        RoadmapMilestone milestone = context.milestone();
        if (milestone.getStatus() == MilestoneStatus.FAILED) {
            planner.tryRequestAdjustment(roadmap, AdjustmentReason.MILESTONE_FAILED);
            return;
        }
        // ------------- [2]. Only a passed one moves on -------------
        if (milestone.getStatus() != MilestoneStatus.PASSED) {
            return;
        }
        // ------------- [3]. Pass the stage -------------
        roadmap.cancelAdjustment();
        RoadmapStage stage = context.stage();
        stage.pass(milestone);
        stageRepo.saveAndFlush(stage);
        // ------------- [4]. Open the next stage, or complete the roadmap; record the step either way -------------
        Optional<RoadmapStage> next = stageRepo.findByRoadmapIdOrderByOrderNoAscCreatedAtAsc(roadmap.getId()).stream()
                .filter(candidate -> candidate.getStatus() == RoadmapStageStatus.LOCKED)
                .filter(candidate -> candidate.getOrderNo() > stage.getOrderNo()).findFirst();
        String before = "[{\"orderNo\":%d,\"status\":\"CURRENT\"}]".formatted(stage.getOrderNo());
        if (next.isPresent()) {
            next.get().open();
            adjustmentRepo
                    .save(RoadmapAdjustment.of(UUID.randomUUID(), roadmap.getId(), AdjustmentReason.MILESTONE_PASSED,
                            before, "[{\"orderNo\":%d,\"status\":\"PASSED\"},{\"orderNo\":%d,\"status\":\"CURRENT\"}]"
                                    .formatted(stage.getOrderNo(), next.get().getOrderNo())));
        } else {
            roadmap.complete(milestone, clock.instant());
            adjustmentRepo
                    .save(RoadmapAdjustment.of(UUID.randomUUID(), roadmap.getId(), AdjustmentReason.MILESTONE_PASSED,
                            before, "[{\"orderNo\":%d,\"status\":\"PASSED\"}]".formatted(stage.getOrderNo())));
        }
    }

    private static NotFoundException notFound(UUID milestoneId) {
        return new NotFoundException("No milestone %s on your roadmap".formatted(milestoneId));
    }
}
