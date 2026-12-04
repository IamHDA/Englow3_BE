package com.englow3.progress.service.impl;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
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
import com.englow3.progress.service.DailyPathService;
import com.englow3.roadmap.api.RoadmapTodayReader;
import com.englow3.shared.persistence.ParallelReads;
import com.englow3.shared.time.StudyCalendar;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

/**
 * Assembles the daily path from what the learner has actually done. Read-only: this screen writes nothing, awards
 * nothing, and stores no plan. Asking for it twice gives the same answer because it is a view over the activity tables,
 * which is also why it cannot be "out of date".
 */
@Service
@RequiredArgsConstructor
public class DailyPathServiceImpl implements DailyPathService {

    /**
     * How many of each kind of outstanding work reach the roadmap. Capped low on purpose - a list of everything the
     * learner has not finished is a backlog, and a backlog is not a plan for one day.
     */
    private static final int TASKS_PER_KIND = 3;

    /** As far back as a streak can reach. Bounded so one learner's long history is not walked on every page load. */
    private static final int STREAK_LOOKBACK_DAYS = 365;

    private final DailyPathQuery pathQuery;
    private final RoadmapTodayReader roadmapToday;
    private final DictationCompletionPolicy dictationCompletionPolicy;
    private final UserDirectory userDirectory;
    private final ParallelReads reads;
    private final Clock clock;
    private final StudyCalendar calendar;

    /**
     * Not transactional: the reads below are independent and run side by side through {@link ParallelReads}, each on
     * its own connection. In sequence they were most of two seconds of round trips.
     */
    public DailyPathResult dailyPath() {
        UUID userId = userDirectory.requireCurrentUserId();
        Instant now = clock.instant();
        LocalDate today = calendar.today();
        Instant startOfToday = calendar.startOfToday();

        var studyDaysRead = reads
                .fork(() -> pathQuery.studyDays(userId, now.minus(STREAK_LOOKBACK_DAYS, ChronoUnit.DAYS)));
        // Points are lifetime, so the window starts at the epoch rather than at the streak lookback: a learner who
        // took three months off has not un-earned the work they did before it.
        var countersRead = reads.fork(() -> pathQuery.counters(userId, startOfToday, now));
        var setsToday = reads.fork(() -> pathQuery.setsStudiedSince(userId, startOfToday));
        var lessonsToday = reads.fork(() -> pathQuery.lessonsPractisedSince(userId, startOfToday));
        var quizzesToday = reads.fork(() -> pathQuery.quizzesAttemptedSince(userId, startOfToday));
        var promptsToday = reads.fork(() -> pathQuery.promptsAssessedSince(userId, startOfToday));
        var translationsToday = reads.fork(() -> pathQuery.translationSetsSince(userId, startOfToday));
        var dueSets = reads.fork(() -> pathQuery.dueSets(userId, now, TASKS_PER_KIND));
        var unfinishedLessons = reads.fork(() -> pathQuery.unfinishedLessons(userId,
                dictationCompletionPolicy.completionThreshold(), TASKS_PER_KIND));
        var unpassedQuizzes = reads.fork(() -> pathQuery.unpassedQuizzes(userId, TASKS_PER_KIND));
        var productiveTasks = reads.fork(() -> pathQuery.productiveTasks(userId, startOfToday, TASKS_PER_KIND * 2));
        var roadmapPlan = reads.fork(() -> roadmapToday.today(userId));

        List<LocalDate> studyDays = studyDaysRead.get();
        var counters = countersRead.get();
        DailyPathQuery.ActivityTotals totals = counters.totals();
        long totalXp = ExperiencePoints.totalXp(new ExperiencePoints.Activity(totals.flashcardReviews(),
                totals.dictationSentences(), totals.quizAttempts(), totals.examAttempts(), totals.productiveAttempts(),
                totals.pronunciationPrompts(), totals.translationSentences()));
        ExperiencePoints.Level level = ExperiencePoints.levelFor(totalXp);

        var plan = roadmapPlan.get();
        // Only after the plan is known, and only when it schedules translation: what a set still pays depends on its
        // sentences, which the roadmap does not carry.
        Map<UUID, Long> untranslated = plan
                .map(found -> pathQuery.untranslatedSentences(userId, translationSetIds(found))).orElse(Map.of());
        var doneToday = new Today(setsToday.get(), lessonsToday.get(), quizzesToday.get(), promptsToday.get(),
                translationsToday.get());
        return new DailyPathResult(StudyStreak.count(studyDays, today), level.totalXp(), level.level(),
                level.xpIntoLevel(), level.levelCostXp(),
                nodes(doneToday, dueSets.get(), unfinishedLessons.get(), unpassedQuizzes.get(), productiveTasks.get(),
                        plan.orElse(null), untranslated),
                quests(counters.quests(), studyDays, today),
                plan.map(RoadmapTodayReader.TodayPlan::stageTitle).orElse(null));
    }

    /**
     * With an active roadmap, the outstanding work is: cards due (spaced repetition keeps its deadline), then the
     * current stage's content in the roadmap's order, then the stage's milestone once its required content is done.
     * Without one, the general rules pick the work.
     */
    private static List<DailyPlan.Node> nodes(Today today, List<DailyPathQuery.DueSet> dueSets,
            List<DailyPathQuery.PendingLesson> unfinishedLessons, List<DailyPathQuery.PendingQuiz> unpassedQuizzes,
            List<DailyPathQuery.ProductiveTask> productiveTasks, RoadmapTodayReader.TodayPlan roadmap,
            Map<UUID, Long> untranslated) {
        Map<UUID, Long> cardsPerSetToday = today.sets().stream().collect(
                Collectors.toMap(DailyPathQuery.StudiedSet::setId, DailyPathQuery.StudiedSet::cardCount, Long::sum));
        Map<UUID, Long> sentencesPerLessonToday = today.lessons().stream().collect(Collectors.toMap(
                DailyPathQuery.PractisedLesson::lessonId, DailyPathQuery.PractisedLesson::sentenceCount, Long::sum));

        List<DailyPlan.Finished> finished = finishedToday(today);

        List<DailyPlan.Candidate> candidates = new ArrayList<>();
        dueSets.forEach(set -> candidates.add(new DailyPlan.Candidate(DailyTaskKind.FLASHCARD_REVIEW, set.setId(),
                set.name(), set.dueCount(), cardsPerSetToday.getOrDefault(set.setId(), 0L), set.completionPercent())));
        if (roadmap != null) {
            productiveTasks.stream().filter(DailyPathQuery.ProductiveTask::submittedToday)
                    .forEach(task -> finished.add(new DailyPlan.Finished(productiveKind(task.skill()), task.examId(),
                            task.title(), 1, null, task.partId())));
            roadmap.items().forEach(item -> roadmapCandidate(item, untranslated).ifPresent(candidates::add));
            if (roadmap.milestone() != null) {
                candidates.add(new DailyPlan.Candidate(DailyTaskKind.MILESTONE, roadmap.milestone().milestoneId(),
                        "Bài kiểm tra cuối giai đoạn: " + roadmap.stageTitle(), 1, 0, null));
            }
            return DailyPlan.buildInPlanOrder(finished, candidates);
        }
        unfinishedLessons.forEach(lesson -> candidates.add(new DailyPlan.Candidate(DailyTaskKind.DICTATION,
                lesson.lessonId(), lesson.title(), lesson.remainingSentences(),
                sentencesPerLessonToday.getOrDefault(lesson.lessonId(), 0L), lesson.completionPercent())));
        unpassedQuizzes.forEach(quiz -> candidates.add(new DailyPlan.Candidate(DailyTaskKind.QUIZ, quiz.quizId(),
                quiz.title(), quiz.questionCount(), 0, quiz.bestScorePercent())));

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

    /**
     * Work finished today, one node per set, lesson, quiz, prompt or translation set. One row per attempt would list
     * the same quiz three times for someone retaking it; the best of today reads as "you did this today, and this is
     * how it went". Prompts and translation sets come already grouped, with the best of today, from the query.
     */
    static List<DailyPlan.Finished> finishedToday(Today today) {
        List<DailyPlan.Finished> finished = new ArrayList<>();
        today.sets().forEach(set -> finished.add(new DailyPlan.Finished(DailyTaskKind.FLASHCARD_REVIEW, set.setId(),
                set.name(), set.cardCount(), set.recallPercent())));
        today.lessons().forEach(lesson -> finished.add(new DailyPlan.Finished(DailyTaskKind.DICTATION,
                lesson.lessonId(), lesson.title(), lesson.sentenceCount(), lesson.accuracyPercent())));
        today.quizzes().stream()
                .collect(Collectors.toMap(DailyPathQuery.AttemptedQuiz::quizId, Function.identity(),
                        (left, right) -> score(left) >= score(right) ? left : right, LinkedHashMap::new))
                .values().forEach(quiz -> finished.add(new DailyPlan.Finished(DailyTaskKind.QUIZ, quiz.quizId(),
                        quiz.title(), 1, quiz.scorePercent())));
        today.prompts().forEach(prompt -> finished.add(new DailyPlan.Finished(DailyTaskKind.PRONUNCIATION,
                prompt.promptId(), prompt.title(), 1, prompt.bestPercent())));
        today.translations().forEach(set -> finished.add(new DailyPlan.Finished(DailyTaskKind.TRANSLATION, set.setId(),
                set.title(), set.sentenceCount(), set.scorePercent())));
        return finished;
    }

    /** What the learner finished today, as read for the daily path. */
    record Today(List<DailyPathQuery.StudiedSet> sets, List<DailyPathQuery.PractisedLesson> lessons,
            List<DailyPathQuery.AttemptedQuiz> quizzes, List<DailyPathQuery.AssessedPrompt> prompts,
            List<DailyPathQuery.TranslatedSet> translations) {
    }

    private static List<UUID> translationSetIds(RoadmapTodayReader.TodayPlan plan) {
        return plan.items().stream().filter(item -> "TRANSLATION_SET".equals(item.kind()))
                .map(RoadmapTodayReader.TodayItem::contentId).toList();
    }

    private static DailyTaskKind productiveKind(String skill) {
        return "WRITING".equals(skill) ? DailyTaskKind.WRITING : DailyTaskKind.SPEAKING;
    }

    /**
     * A roadmap item as a daily-path candidate. An exam part is a Writing/Speaking node of its paper, keyed as the
     * suggestions of {@code productiveTasks} are (paper in {@code targetId}, part in {@code partId}), so the two never
     * list the same part twice. A translation set counts its sentences not yet translated, from {@code untranslated},
     * so the node's reward is what finishing it pays. A kind this does not know yields no node.
     */
    static Optional<DailyPlan.Candidate> roadmapCandidate(RoadmapTodayReader.TodayItem item,
            Map<UUID, Long> untranslated) {
        Integer percent = item.percentDone() == 0 ? null : item.percentDone();
        DailyTaskKind kind = switch (item.kind()) {
            case "FLASHCARD_SET" -> DailyTaskKind.FLASHCARD_REVIEW;
            case "DICTATION_LESSON" -> DailyTaskKind.DICTATION;
            case "QUIZ" -> DailyTaskKind.QUIZ;
            case "SPEAKING_PROMPT" -> DailyTaskKind.PRONUNCIATION;
            case "TRANSLATION_SET" -> DailyTaskKind.TRANSLATION;
            case "EXAM_PART" -> productiveKind(item.skill());
            default -> null;
        };
        if (kind == null || ("EXAM_PART".equals(item.kind()) && item.examId() == null)) {
            return Optional.empty();
        }
        return Optional.of(switch (item.kind()) {
            case "EXAM_PART" ->
                    new DailyPlan.Candidate(kind, item.examId(), item.title(), 1, 0, percent, item.contentId());
            case "TRANSLATION_SET" -> new DailyPlan.Candidate(kind, item.contentId(), item.title(),
                    untranslated.getOrDefault(item.contentId(), 0L), 0, percent);
            default -> new DailyPlan.Candidate(kind, item.contentId(), item.title(), 1, 0, percent);
        });
    }

    private static List<DailyQuests.Quest> quests(DailyPathQuery.QuestCounts counts, List<LocalDate> studyDays,
            LocalDate today) {
        // Counted from the list already fetched for the streak rather than with another query.
        LocalDate weekStart = today.minusDays(DailyQuests.WEEK_DAYS - 1L);
        long studyDaysThisWeek = studyDays.stream().filter(day -> !day.isBefore(weekStart)).count();

        return DailyQuests.forToday(new DailyQuests.TodayActivity(counts.cardsReviewedToday(), counts.cardsDueNow(),
                counts.quizzesPassedToday(), counts.sentencesTypedToday(), studyDaysThisWeek));
    }

    private static int score(DailyPathQuery.AttemptedQuiz quiz) {
        return quiz.scorePercent() == null ? -1 : quiz.scorePercent();
    }
}
