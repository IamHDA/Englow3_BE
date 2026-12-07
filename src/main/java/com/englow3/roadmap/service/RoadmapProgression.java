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

import lombok.RequiredArgsConstructor;

/**
 * Moves a roadmap on once a milestone has a result: the next stage, the finish, or a replan.
 * <p>
 * Joins the caller's transaction; every method expects one to be open.
 */
@Service
@RequiredArgsConstructor
public class RoadmapProgression {

    /** A milestone with its stage and roadmap, all locked, the roadmap the learner's own and active. */
    public record MilestoneContext(LearningRoadmap roadmap, RoadmapStage stage, RoadmapMilestone milestone) {
    }

    /** How far past a stage's planned end the plan is rebuilt around where the learner really is. */
    static final int BEHIND_SCHEDULE_DAYS = 7;

    private final LearningRoadmapRepository roadmapRepo;
    private final RoadmapStageRepository stageRepo;
    private final RoadmapMilestoneRepository milestoneRepo;
    private final RoadmapAdjustmentRepository adjustmentRepo;
    private final RoadmapPlanner planner;
    private final ScoredExamAttemptReader sittings;
    private final Clock clock;
    private final StudyCalendar calendar;

    /** The milestone of the learner's current stage, or a refusal saying why it cannot be taken now. */
    public MilestoneContext locate(UUID userId, UUID milestoneId) {
        RoadmapMilestone milestone = milestoneRepo.findById(milestoneId).orElseThrow(() -> notFound(milestoneId));
        RoadmapStage stage = stageRepo.findById(milestone.getStageId()).orElseThrow(() -> notFound(milestoneId));
        // Roadmap first, then milestone: every writer locks in this order.
        LearningRoadmap roadmap = roadmapRepo.findByIdForUpdate(stage.getRoadmapId())
                .filter(found -> found.getUserId().equals(userId)).orElseThrow(() -> notFound(milestoneId));
        if (roadmap.getStatus() != RoadmapStatus.ACTIVE) {
            throw new ConflictException("ROADMAP_NOT_ACTIVE", "This roadmap is not active");
        }
        if (stage.getStatus() != RoadmapStageStatus.CURRENT) {
            throw new ConflictException("MILESTONE_NOT_CURRENT", "Only the current stage's milestone can be taken");
        }
        return new MilestoneContext(roadmap, stage,
                milestoneRepo.findByIdForUpdate(milestoneId).orElseThrow(() -> notFound(milestoneId)));
    }

    /** As {@link #locate}, empty instead of refusing - for a result arriving after the plan moved on. */
    public Optional<MilestoneContext> find(UUID userId, UUID milestoneId) {
        try {
            return Optional.of(locate(userId, milestoneId));
        } catch (NotFoundException | ConflictException movedOn) {
            return Optional.empty();
        }
    }

    /**
     * Brings an active roadmap up to date with the learner's activity: counts a new sitting of the current mock paper,
     * and asks for a replan when the current stage is a week past its planned end. Joins the caller's transaction.
     *
     * @return the roadmap as it now stands (locked, when anything changed)
     */
    public LearningRoadmap catchUp(LearningRoadmap roadmap) {
        LearningRoadmap current = recordLatestMockSitting(roadmap).map(MilestoneContext::roadmap).orElse(roadmap);
        if (isFarBehind(current)) {
            LearningRoadmap locked = roadmapRepo.findByIdForUpdate(current.getId()).orElseThrow();
            if (isFarBehind(locked)) {
                planner.tryRequestAdjustment(locked, AdjustmentReason.BEHIND_SCHEDULE);
            }
            current = locked;
        }
        return current;
    }

    /**
     * The current stage ran a week past its planned end, nothing is being replanned, and no automatic replan failed
     * today already - otherwise every check would spend another of the day's attempts on the same failure.
     */
    private boolean isFarBehind(LearningRoadmap roadmap) {
        if (roadmap.getStatus() != RoadmapStatus.ACTIVE || roadmap.isAdjusting()) {
            return false;
        }
        if (roadmap.getFailureCode() != null && roadmap.getUpdatedAt() != null
                && !calendar.dayOf(roadmap.getUpdatedAt()).isBefore(calendar.today())) {
            return false;
        }
        java.time.LocalDate today = calendar.today();
        return stageRepo.findFirstByRoadmapIdAndStatus(roadmap.getId(), RoadmapStageStatus.CURRENT)
                .map(stage -> stage.getPlannedEnd().plusDays(BEHIND_SCHEDULE_DAYS).isBefore(today)).orElse(false);
    }

    /**
     * The learner sits the current stage's mock paper on the usual exam screens. The newest scored full sitting since
     * the stage began, if not already counted, is taken as the milestone's result and acted on.
     *
     * @return the milestone, locked and settled, when a sitting was recorded
     */
    public Optional<MilestoneContext> recordLatestMockSitting(LearningRoadmap roadmap) {
        if (roadmap.getStatus() != RoadmapStatus.ACTIVE) {
            return Optional.empty();
        }
        Optional<RoadmapStage> current = stageRepo.findFirstByRoadmapIdAndStatus(roadmap.getId(),
                RoadmapStageStatus.CURRENT);
        Optional<RoadmapMilestone> milestone = current.flatMap(stage -> milestoneRepo.findByStageId(stage.getId()))
                .filter(found -> found.getKind() == MilestoneKind.CERTIFICATE_MOCK)
                // A row from before D-EXAM-1 names no paper: nothing to look for; a replan replaces it.
                .filter(found -> found.getExamId() != null)
                .filter(found -> found.getStatus() != MilestoneStatus.PASSED);
        if (milestone.isEmpty()) {
            return Optional.empty();
        }
        var sitting = sittings.latestFullSitting(milestone.get().getExamId(), roadmap.getUserId(),
                openedAt(current.get()));
        if (sitting.isEmpty() || sitting.get().attemptId().equals(milestone.get().getResultExamAttemptId())
                || sitting.get().convertedScore() == null) {
            return Optional.empty();
        }
        MilestoneContext context = locate(roadmap.getUserId(), milestone.get().getId());
        if (sitting.get().attemptId().equals(context.milestone().getResultExamAttemptId())
                || milestoneRepo.wasUsedInPassedMilestone(roadmap.getId(), sitting.get().attemptId())) {
            return Optional.empty();
        }
        context.milestone().recordMockSitting(sitting.get().attemptId(), sitting.get().examId(), sitting.get().scored(),
                sitting.get().full(), sitting.get().convertedScore(), clock.instant());
        settle(context);
        return Optional.of(context);
    }

    /**
     * The learner's level check - a scored full sitting of the LEVEL_CHECK paper - counted as the result of the current
     * stage's level-check milestone and acted on. Only a sitting begun since the stage opened counts, as for a mock,
     * and a sitting is taken once; anything else changes nothing.
     *
     * @return the milestone, locked and settled, when the result was recorded
     */
    public Optional<MilestoneContext> recordLevelCheck(UUID userId, UUID examAttemptId, java.time.Instant startedAt,
            CefrLevel level) {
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
        Optional<MilestoneContext> located = find(userId, milestone.get().getId());
        if (located.isEmpty() || examAttemptId.equals(located.get().milestone().getResultExamAttemptId())
                || milestoneRepo.wasUsedInPassedMilestone(located.get().roadmap().getId(), examAttemptId)) {
            return Optional.empty();
        }
        located.get().milestone().recordLevelCheck(examAttemptId, level, clock.instant());
        settle(located.get());
        return located;
    }

    /**
     * When the stage became the one being worked on: the moment the previous stage's milestone was passed, or the
     * stage's creation for the first. Only a sitting since then can close it - otherwise the sitting that passed one
     * stage would be counted again for the next stage's mock on the same paper.
     */
    public java.time.Instant openedAt(RoadmapStage stage) {
        java.time.Instant opened = stage.getCreatedAt();
        Optional<java.time.Instant> previousPass = stageRepo
                .findByRoadmapIdOrderByOrderNoAscCreatedAtAsc(stage.getRoadmapId()).stream()
                .filter(other -> other.getStatus() == RoadmapStageStatus.PASSED)
                .filter(other -> other.getOrderNo() < stage.getOrderNo()).reduce((first, second) -> second)
                .flatMap(previous -> milestoneRepo.findByStageId(previous.getId()))
                .map(RoadmapMilestone::getAchievedAt);
        return previousPass.filter(passed -> passed.isAfter(opened)).orElse(opened);
    }

    /** Acts on the result just recorded on the milestone. */
    public void settle(MilestoneContext context) {
        LearningRoadmap roadmap = context.roadmap();
        RoadmapMilestone milestone = context.milestone();
        if (milestone.getStatus() == MilestoneStatus.FAILED) {
            planner.tryRequestAdjustment(roadmap, AdjustmentReason.MILESTONE_FAILED);
            return;
        }
        if (milestone.getStatus() != MilestoneStatus.PASSED) {
            return;
        }
        // Any replan in flight started from the stage just passed; let it go rather than apply it behind the learner.
        roadmap.cancelAdjustment();
        RoadmapStage stage = context.stage();
        stage.pass(milestone);
        // Flushed before the next stage opens: only one stage may be current at a time, and Hibernate does not
        // promise to write two updates in the order they were made.
        stageRepo.saveAndFlush(stage);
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
        return new NotFoundException("MILESTONE_NOT_FOUND", "No milestone %s on your roadmap".formatted(milestoneId));
    }
}
