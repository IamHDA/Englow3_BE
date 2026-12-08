package com.englow3.progress.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.englow3.dictation.api.DictationCompletionPolicy;
import com.englow3.progress.dto.result.DailyPathResult;
import com.englow3.progress.entity.DailyTaskKind;
import com.englow3.progress.helper.DailyPlan;
import com.englow3.progress.helper.DailyQuests;
import com.englow3.progress.helper.ExperiencePoints;
import com.englow3.progress.helper.StudyStreak;
import com.englow3.progress.query.DailyPathQuery;
import com.englow3.roadmap.api.RoadmapTodayReader;
import com.englow3.shared.persistence.ParallelReads;
import com.englow3.shared.time.StudyCalendar;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class DailyPathService {

    private static final int TASKS_PER_KIND = 3;

    private static final int STREAK_LOOKBACK_DAYS = 365;

    private final DailyPathQuery pathQuery;
    private final RoadmapTodayReader roadmapToday;
    private final DictationCompletionPolicy dictationCompletionPolicy;
    private final UserDirectory userDirectory;
    private final ParallelReads reads;
    private final Clock clock;
    private final StudyCalendar calendar;

    public DailyPathResult dailyPath() {
        // ------------- [1]. Read the clock once for the whole path -------------
        UUID userId = userDirectory.requireCurrentUserId();
        Instant now = clock.instant();
        LocalDate today = calendar.today();
        Instant startOfToday = calendar.startOfToday();

        // ------------- [2]. Start every read in parallel -------------
        var studyDaysRead = reads
                .fork(() -> pathQuery.studyDays(userId, now.minus(STREAK_LOOKBACK_DAYS, ChronoUnit.DAYS)));
        var countersRead = reads.fork(() -> pathQuery.counters(userId, startOfToday, now));
        var setsToday = reads.fork(() -> pathQuery.setsStudiedSince(userId, startOfToday));
        var lessonsToday = reads.fork(() -> pathQuery.lessonsPractisedSince(userId, startOfToday));
        var dueSets = reads.fork(() -> pathQuery.dueSets(userId, now, TASKS_PER_KIND));
        var unfinishedLessons = reads.fork(() -> pathQuery.unfinishedLessons(userId,
                dictationCompletionPolicy.completionThreshold(), TASKS_PER_KIND));
        var productiveTasks = reads.fork(() -> pathQuery.productiveTasks(userId, startOfToday, TASKS_PER_KIND * 2));
        var roadmapPlan = reads.fork(() -> roadmapToday.today(userId));

        // ------------- [3]. Work out the streak, XP and level -------------
        List<LocalDate> studyDays = studyDaysRead.get();
        var counters = countersRead.get();
        DailyPathQuery.ActivityTotals totals = counters.totals();
        long totalXp = ExperiencePoints.totalXp(new ExperiencePoints.Activity(totals.flashcardReviews(),
                totals.dictationSentences(), totals.examAttempts(), totals.productiveAttempts()));
        ExperiencePoints.Level level = ExperiencePoints.levelFor(totalXp);

        // ------------- [4]. Build the path, the quests and the stage title -------------
        var plan = roadmapPlan.get();
        var doneToday = new Today(setsToday.get(), lessonsToday.get());
        return new DailyPathResult(StudyStreak.count(studyDays, today), level.totalXp(), level.level(),
                level.xpIntoLevel(), level.levelCostXp(),
                nodes(doneToday, dueSets.get(), unfinishedLessons.get(), productiveTasks.get(), plan.orElse(null)),
                quests(counters.quests(), studyDays, today),
                plan.map(RoadmapTodayReader.TodayPlan::stageTitle).orElse(null));
    }

    private static List<DailyPlan.Node> nodes(Today today, List<DailyPathQuery.DueSet> dueSets,
            List<DailyPathQuery.PendingLesson> unfinishedLessons, List<DailyPathQuery.ProductiveTask> productiveTasks,
            RoadmapTodayReader.TodayPlan roadmap) {
        // ------------- [1]. Count what was already studied today -------------
        Map<UUID, Long> cardsPerSetToday = today.sets().stream().collect(
                Collectors.toMap(DailyPathQuery.StudiedSet::setId, DailyPathQuery.StudiedSet::cardCount, Long::sum));
        Map<UUID, Long> sentencesPerLessonToday = today.lessons().stream().collect(Collectors.toMap(
                DailyPathQuery.PractisedLesson::lessonId, DailyPathQuery.PractisedLesson::sentenceCount, Long::sum));

        List<DailyPlan.Finished> finished = finishedToday(today);

        // ------------- [2]. Due flashcard sets are always candidates -------------
        List<DailyPlan.Candidate> candidates = new ArrayList<>();
        dueSets.forEach(set -> candidates.add(new DailyPlan.Candidate(DailyTaskKind.FLASHCARD_REVIEW, set.setId(),
                set.name(), set.dueCount(), cardsPerSetToday.getOrDefault(set.setId(), 0L), set.completionPercent())));
        // ------------- [3]. With a roadmap, the roadmap decides the order -------------
        if (roadmap != null) {
            productiveTasks.stream().filter(DailyPathQuery.ProductiveTask::submittedToday)
                    .forEach(task -> finished.add(new DailyPlan.Finished(productiveKind(task.skill()), task.examId(),
                            task.title(), 1, null, task.partId())));
            roadmap.items().forEach(item -> roadmapCandidate(item).ifPresent(candidates::add));
            if (roadmap.milestone() != null) {
                candidates.add(new DailyPlan.Candidate(DailyTaskKind.MILESTONE, roadmap.milestone().milestoneId(),
                        "Bài kiểm tra cuối giai đoạn: " + roadmap.stageTitle(), 1, 0, null));
            }
            return DailyPlan.buildInPlanOrder(finished, candidates);
        }
        // ------------- [4]. Without one, add unfinished lessons and productive tasks -------------
        unfinishedLessons.forEach(lesson -> candidates.add(new DailyPlan.Candidate(DailyTaskKind.DICTATION,
                lesson.lessonId(), lesson.title(), lesson.remainingSentences(),
                sentencesPerLessonToday.getOrDefault(lesson.lessonId(), 0L), lesson.completionPercent())));

        productiveTasks.forEach(task -> {
            var kind = productiveKind(task.skill());
            if (task.submittedToday()) {
                finished.add(new DailyPlan.Finished(kind, task.examId(), task.title(), 1, null, task.partId()));
            } else if (task.unsubmitted()) {
                candidates.add(new DailyPlan.Candidate(kind, task.examId(), task.title(), 1, 0, null, task.partId()));
            }
        });
        return DailyPlan.build(finished, candidates);
    }

    static List<DailyPlan.Finished> finishedToday(Today today) {
        List<DailyPlan.Finished> finished = new ArrayList<>();
        today.sets().forEach(set -> finished.add(new DailyPlan.Finished(DailyTaskKind.FLASHCARD_REVIEW, set.setId(),
                set.name(), set.cardCount(), set.recallPercent())));
        today.lessons().forEach(lesson -> finished.add(new DailyPlan.Finished(DailyTaskKind.DICTATION,
                lesson.lessonId(), lesson.title(), lesson.sentenceCount(), lesson.accuracyPercent())));
        return finished;
    }

    record Today(List<DailyPathQuery.StudiedSet> sets, List<DailyPathQuery.PractisedLesson> lessons) {
    }

    private static DailyTaskKind productiveKind(String skill) {
        return "WRITING".equals(skill) ? DailyTaskKind.WRITING : DailyTaskKind.SPEAKING;
    }

    static Optional<DailyPlan.Candidate> roadmapCandidate(RoadmapTodayReader.TodayItem item) {
        // ------------- [1]. Map the roadmap item to a daily task kind -------------
        Integer percent = item.percentDone() == 0 ? null : item.percentDone();
        DailyTaskKind kind = switch (item.kind()) {
            case "FLASHCARD_SET" -> DailyTaskKind.FLASHCARD_REVIEW;
            case "DICTATION_LESSON" -> DailyTaskKind.DICTATION;
            case "EXAM_PART" -> productiveKind(item.skill());
            default -> null;
        };
        if (kind == null || ("EXAM_PART".equals(item.kind()) && item.examId() == null)) {
            return Optional.empty();
        }
        // ------------- [2]. Build the candidate; an exam part points at its exam -------------
        return Optional.of("EXAM_PART".equals(item.kind())
                ? new DailyPlan.Candidate(kind, item.examId(), item.title(), 1, 0, percent, item.contentId())
                : new DailyPlan.Candidate(kind, item.contentId(), item.title(), 1, 0, percent));
    }

    private static List<DailyQuests.Quest> quests(DailyPathQuery.QuestCounts counts, List<LocalDate> studyDays,
            LocalDate today) {
        LocalDate weekStart = today.minusDays(DailyQuests.WEEK_DAYS - 1L);
        long studyDaysThisWeek = studyDays.stream().filter(day -> !day.isBefore(weekStart)).count();

        return DailyQuests.forToday(new DailyQuests.TodayActivity(counts.cardsReviewedToday(), counts.cardsDueNow(),
                counts.sentencesTypedToday(), studyDaysThisWeek));
    }
}
