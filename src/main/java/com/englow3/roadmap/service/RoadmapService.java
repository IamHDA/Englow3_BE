package com.englow3.roadmap.service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.exam.api.ScoredExamAttemptReader;
import com.englow3.roadmap.dto.result.RoadmapResult;
import com.englow3.roadmap.entity.AdjustmentReason;
import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.entity.LearningRoadmap;
import com.englow3.roadmap.entity.RoadmapContentKind;
import com.englow3.roadmap.entity.RoadmapGoalType;
import com.englow3.roadmap.entity.RoadmapItem;
import com.englow3.roadmap.entity.RoadmapMilestone;
import com.englow3.roadmap.entity.RoadmapSchedule;
import com.englow3.roadmap.entity.RoadmapStage;
import com.englow3.roadmap.entity.RoadmapStageStatus;
import com.englow3.roadmap.entity.RoadmapStatus;
import com.englow3.roadmap.query.ContentCatalogueQuery;
import com.englow3.roadmap.query.ItemProgressQuery;
import com.englow3.roadmap.repository.LearningRoadmapRepository;
import com.englow3.roadmap.repository.RoadmapAdjustmentRepository;
import com.englow3.roadmap.repository.RoadmapItemRepository;
import com.englow3.roadmap.repository.RoadmapMilestoneRepository;
import com.englow3.roadmap.repository.RoadmapStageRepository;
import com.englow3.roadmap.service.RoadmapProgression.MilestoneContext;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.time.StudyCalendar;
import com.englow3.user.api.LearnerGoalReader;
import com.englow3.user.api.LearnerGoalReader.Goal;
import com.englow3.user.api.UserDirectory;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RoadmapService {

    private final LearningRoadmapRepository roadmapRepo;
    private final RoadmapStageRepository stageRepo;
    private final RoadmapItemRepository itemRepo;
    private final RoadmapMilestoneRepository milestoneRepo;
    private final RoadmapAdjustmentRepository adjustmentRepo;
    private final RoadmapPlanner planner;
    private final RoadmapProgression progression;
    private final ItemProgressQuery itemProgress;
    private final ContentCatalogueQuery catalogue;
    private final LearnerGoalReader goalReader;
    private final ScoredExamAttemptReader sittings;
    private final UserDirectory userDirectory;
    private final StudyCalendar calendar;
    private final Clock clock;
    private final EntityManager entityManager;

    @Transactional
    public Optional<RoadmapResult> current() {
        UUID userId = userDirectory.requireCurrentUserId();
        Optional<LearningRoadmap> found = roadmapRepo.findOpen(userId)
                .or(() -> roadmapRepo.findFirstByUserIdOrderByCreatedAtDesc(userId));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(assemble(progression.catchUp(found.get())));
    }

    @Transactional
    public RoadmapResult create() {
        // ------------- [1]. The learner's goal, complete, and a known starting level -------------
        UUID userId = userDirectory.requireCurrentUserId();
        Goal goal = goalReader.read(userId).orElseThrow(() -> new NotFoundException("Finish onboarding first"));
        CefrLevel start = CefrLevel.parse(goal.currentLevel())
                .orElseThrow(() -> new BadRequestException("ROADMAP_LEVEL_UNKNOWN",
                        "Your current level is not known yet; take the level test first"));
        CefrLevel targetLevel = CefrLevel.parse(goal.targetLevel()).orElse(null);
        if (goal.certificateLearner() ? goal.targetCertificate() == null || goal.targetScore() == null
                : targetLevel == null) {
            throw new BadRequestException("ROADMAP_GOAL_INCOMPLETE", "Set your goal before asking for a roadmap");
        }

        // ------------- [2]. Keep or adjust an open roadmap of this kind; supersede another kind -------------
        Optional<LearningRoadmap> open = lockOpen(userId);
        if (open.isPresent()) {
            LearningRoadmap roadmap = open.get();
            if (sameKind(roadmap, goal)) {
                // A goal already written in whose adjustment failed is asked for again, not kept on the old stages.
                boolean failedChange = roadmap.getStatus() == RoadmapStatus.ACTIVE && !roadmap.isAdjusting()
                        && roadmap.getFailureCode() != null;
                if (sameTarget(roadmap, goal, targetLevel) && !failedChange) {
                    return assemble(roadmap);
                }
                if (roadmap.getStatus() == RoadmapStatus.GENERATING) {
                    throw new ConflictException("ROADMAP_GENERATING", "Your roadmap is still being made");
                }
                requireAboveReached(roadmap, targetLevel);
                roadmap.changeGoal(goal.targetScore(), targetLevel, goal.targetDate(), goal.dailyStudyMinutes());
                planner.requestAdjustment(roadmap, AdjustmentReason.GOAL_CHANGED);
                return assemble(roadmap);
            }
            roadmap.supersede(clock.instant());
            roadmapRepo.saveAndFlush(roadmap);
        }

        // ------------- [3]. A new roadmap, waiting for its first plan -------------
        UUID token = UUID.randomUUID();
        LearningRoadmap roadmap = goal.certificateLearner()
                ? LearningRoadmap.forCertificate(UUID.randomUUID(), userId, goal.targetCertificate(),
                        goal.targetScore(), goal.targetDate(), start, goal.currentScore(), goal.dailyStudyMinutes(),
                        token)
                : LearningRoadmap.forLevel(UUID.randomUUID(), userId, targetLevel, goal.targetDate(), start,
                        goal.dailyStudyMinutes(), token);
        roadmapRepo.saveAndFlush(roadmap);
        planner.requestFirstPlan(roadmap);
        return assemble(roadmap);
    }

    @Transactional
    public void abandon() {
        UUID userId = userDirectory.requireCurrentUserId();
        LearningRoadmap roadmap = lockOpen(userId)
                .orElseThrow(() -> new NotFoundException("You have no roadmap in progress"));
        roadmap.abandon(clock.instant());
    }

    @Transactional
    public RoadmapResult recordMockSitting(UUID milestoneId, UUID examAttemptId) {
        // ------------- [1]. The caller's milestone and their own sitting -------------
        UUID userId = userDirectory.requireCurrentUserId();
        MilestoneContext context = progression.locate(userId, milestoneId);
        var sitting = sittings.read(examAttemptId, userId)
                .orElseThrow(() -> new NotFoundException("No sitting %s of yours".formatted(examAttemptId)));
        // ------------- [2]. Taken since the stage began, and not used for an earlier milestone -------------
        if (sitting.startedAt().isBefore(progression.openedAt(context.stage()))) {
            throw new BadRequestException("MILESTONE_SITTING_TOO_OLD",
                    "Only a sitting taken since this stage began counts");
        }
        if (milestoneRepo.wasUsedInPassedMilestone(context.roadmap().getId(), examAttemptId)) {
            throw new ConflictException("MILESTONE_SITTING_ALREADY_USED",
                    "This sitting already passed an earlier milestone; take a new test");
        }
        // ------------- [3]. Record it and move the roadmap on -------------
        context.milestone().recordMockSitting(examAttemptId, sitting.examId(), sitting.scored(), sitting.fullMode(),
                sitting.convertedScore(), clock.instant());
        progression.settle(context);
        return assemble(context.roadmap());
    }

    /**
     * The open roadmap, locked and re-read: the unlocked read may be stale, and the lock returns that same instance.
     */
    private Optional<LearningRoadmap> lockOpen(UUID userId) {
        return roadmapRepo.findOpen(userId).flatMap(found -> roadmapRepo.findByIdForUpdate(found.getId()))
                .filter(roadmap -> {
                    entityManager.refresh(roadmap);
                    return roadmap.getStatus().isOpen();
                });
    }

    /** A level the learner has already passed can never be planned towards. */
    private void requireAboveReached(LearningRoadmap roadmap, CefrLevel targetLevel) {
        if (roadmap.getGoalType() != RoadmapGoalType.LEVEL) {
            return;
        }
        stageRepo.findByRoadmapIdOrderByOrderNoAscCreatedAtAsc(roadmap.getId()).stream()
                .filter(stage -> stage.getStatus() == RoadmapStageStatus.PASSED).reduce((first, last) -> last)
                .filter(passed -> !targetLevel.isAbove(passed.getToLevel())).ifPresent(passed -> {
                    throw new BadRequestException("ROADMAP_TARGET_ALREADY_REACHED",
                            "You have already reached %s; choose a higher target".formatted(passed.getToLevel()));
                });
    }

    private static boolean sameKind(LearningRoadmap roadmap, Goal goal) {
        return goal.certificateLearner()
                ? roadmap.getGoalType() == RoadmapGoalType.CERTIFICATE
                        && Objects.equals(roadmap.getTargetCertificate(), goal.targetCertificate())
                : roadmap.getGoalType() == RoadmapGoalType.LEVEL;
    }

    private static boolean sameTarget(LearningRoadmap roadmap, Goal goal, CefrLevel targetLevel) {
        boolean sameFinish = roadmap.getGoalType() == RoadmapGoalType.CERTIFICATE
                ? roadmap.getTargetScore().compareTo(goal.targetScore()) == 0
                : roadmap.getTargetLevel() == targetLevel;
        return sameFinish && Objects.equals(roadmap.getTargetDate(), goal.targetDate())
                && Objects.equals(roadmap.getDailyMinutes(), goal.dailyStudyMinutes());
    }

    private RoadmapResult assemble(LearningRoadmap roadmap) {
        // ------------- [1]. Stages in force, their items and milestones -------------
        List<RoadmapStage> stages = stageRepo.findByRoadmapIdOrderByOrderNoAscCreatedAtAsc(roadmap.getId()).stream()
                .filter(RoadmapStage::isInForce).toList();
        List<UUID> stageIds = stages.stream().map(RoadmapStage::getId).toList();
        Map<UUID, List<RoadmapItem>> itemsByStage = stageIds.isEmpty() ? Map.of()
                : itemRepo.findByStageIdInOrderByStageIdAscOrderNoAsc(stageIds).stream()
                        .collect(Collectors.groupingBy(RoadmapItem::getStageId));
        Map<UUID, RoadmapMilestone> milestones = stageIds.isEmpty() ? Map.of()
                : milestoneRepo.findByStageIdIn(stageIds).stream()
                        .collect(Collectors.toMap(RoadmapMilestone::getStageId, Function.identity()));
        // ------------- [2]. The learner's progress on each item, and the exam of each exam part -------------
        Map<RoadmapContentKind, List<UUID>> byKind = new EnumMap<>(RoadmapContentKind.class);
        itemsByStage.values().stream().flatMap(List::stream).forEach(item -> byKind
                .computeIfAbsent(item.getContentKind(), kind -> new ArrayList<>()).add(item.getContentId()));
        Set<UUID> existing = itemProgress.existing(byKind);
        Map<UUID, Integer> done = itemProgress.percentDone(roadmap.getUserId(), byKind);
        Map<UUID, UUID> examIds = catalogue
                .examIdsOfParts(byKind.getOrDefault(RoadmapContentKind.EXAM_PART, List.of()));

        // ------------- [3]. Behind schedule when the current stage should have ended -------------
        LocalDate today = calendar.today();
        RoadmapSchedule schedule = stages.stream().filter(stage -> stage.getStatus() == RoadmapStageStatus.CURRENT)
                .anyMatch(stage -> stage.getPlannedEnd().isBefore(today)) ? RoadmapSchedule.BEHIND
                        : RoadmapSchedule.ON_TRACK;
        // ------------- [4]. Stage views and recent adjustments -------------
        List<RoadmapResult.Stage> stageResults = stages.stream()
                .map(stage -> stage(stage, itemsByStage.getOrDefault(stage.getId(), List.of()),
                        milestones.get(stage.getId()), existing, done, examIds))
                .toList();
        List<RoadmapResult.Adjustment> adjustments = adjustmentRepo
                .findTop10ByRoadmapIdOrderByCreatedAtDesc(roadmap.getId()).stream()
                .map(adjustment -> new RoadmapResult.Adjustment(adjustment.getReason(), adjustment.getCreatedAt()))
                .toList();
        return new RoadmapResult(roadmap.getId(), roadmap.getStatus(), roadmap.getGoalType(),
                roadmap.getTargetCertificate(), roadmap.getTargetScore(), roadmap.getTargetLevel(),
                roadmap.getTargetDate(), roadmap.getStartLevel(), roadmap.getStartScore(), roadmap.getDailyMinutes(),
                roadmap.isAdjusting(), roadmap.getPendingReason(), roadmap.getFailureCode(), schedule,
                roadmap.getCreatedAt(), roadmap.getCompletedAt(), stageResults, adjustments);
    }

    private static RoadmapResult.Stage stage(RoadmapStage stage, List<RoadmapItem> items, RoadmapMilestone milestone,
            Set<UUID> existing, Map<UUID, Integer> done, Map<UUID, UUID> examIds) {
        // ------------- [1]. Each item whose content still exists, with the learner's progress -------------
        List<RoadmapResult.Item> itemResults = items.stream().filter(item -> existing.contains(item.getContentId()))
                .map(item -> {
                    int percent = done.getOrDefault(item.getContentId(), 0);
                    return new RoadmapResult.Item(item.getId(), item.getContentKind(), item.getContentId(),
                            examIds.get(item.getContentId()), item.getTitle(), item.getSkill(), item.isRequired(),
                            item.getTargetPercent(), item.getPlannedWeek(), item.getEstimatedMinutes(), percent,
                            percent >= item.getTargetPercent());
                }).toList();
        // ------------- [2]. Progress counts required items; the milestone opens once all are done -------------
        List<RoadmapResult.Item> required = itemResults.stream().filter(RoadmapResult.Item::required).toList();
        int percentDone = required.isEmpty() ? 100
                : (int) required.stream()
                        .mapToInt(item -> Math.min(100, item.percentDone() * 100 / item.targetPercent())).average()
                        .orElse(0);
        boolean ready = required.stream().allMatch(RoadmapResult.Item::done);
        RoadmapResult.Milestone milestoneResult = milestone == null ? null
                : new RoadmapResult.Milestone(milestone.getId(), milestone.getKind(), milestone.getExamId(),
                        milestone.getRequiredScore(), milestone.getRequiredLevel(), milestone.getStatus(),
                        milestone.getResultScore(), milestone.getResultLevel(), milestone.getAttemptCount(),
                        milestone.getAchievedAt(), ready);
        // ------------- [3]. Assemble the stage -------------
        List<String> skills = stage.getFocusSkills().isBlank() ? List.of()
                : Arrays.asList(stage.getFocusSkills().split(","));
        return new RoadmapResult.Stage(stage.getId(), stage.getOrderNo(), stage.getTitle(), stage.getSummary(),
                stage.getFromLevel(), stage.getToLevel(), skills, stage.getPlannedStart(), stage.getPlannedEnd(),
                stage.getStatus(), percentDone, itemResults, milestoneResult);
    }
}
