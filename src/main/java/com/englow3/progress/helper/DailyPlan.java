package com.englow3.progress.helper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.englow3.progress.entity.DailyTaskKind;
import com.englow3.progress.entity.DailyTaskStatus;

/**
 * Turns real outstanding work and today's finished work into the ordered list the roadmap draws. Pure, because the
 * awkward cases are all about which of two views of the same set wins, and that deserves to be pinned down without a
 * database.
 * <p>
 * Nothing here invents a task. Every node points at a set, lesson or quiz that exists, and the figures on it are counts
 * of rows.
 */
public final class DailyPlan {

    private DailyPlan() {
    }

    /**
     * Work the learner still owes.
     *
     * @param unitsRemaining
     *            cards due, sentences not cleared, questions in an unpassed quiz, or sentences of a translation set not
     *            yet translated
     * @param unitsDoneToday
     *            how much of it they have already got through today
     * @param completionPercent
     *            how far through the whole set/lesson/quiz they are, or null when they have never touched it
     * @param partId
     *            the part of the paper {@code targetId} names that is to be practised (Writing and Speaking), else null
     */
    public record Candidate(DailyTaskKind kind, UUID targetId, String title, long unitsRemaining, long unitsDoneToday,
            Integer completionPercent, UUID partId) {
        public Candidate(DailyTaskKind kind, UUID targetId, String title, long unitsRemaining, long unitsDoneToday,
                Integer completionPercent) {
            this(kind, targetId, title, unitsRemaining, unitsDoneToday, completionPercent, null);
        }
    }

    /** Work finished today. */
    public record Finished(DailyTaskKind kind, UUID targetId, String title, long unitsDoneToday,
            Integer completionPercent, UUID partId) {
        public Finished(DailyTaskKind kind, UUID targetId, String title, long unitsDoneToday,
                Integer completionPercent) {
            this(kind, targetId, title, unitsDoneToday, completionPercent, null);
        }
    }

    public record Node(DailyTaskKind kind, DailyTaskStatus status, UUID targetId, UUID partId, String title, int order,
            long unitsRemaining, long unitsDoneToday, Integer completionPercent, long xpReward) {
    }

    /**
     * Scheduled work first. Spaced repetition is the only part of this product with a deadline - a card reviewed a week
     * late is a card the schedule has lost - while a quiz or a dictation lesson is equally useful whenever it is done.
     * Translation, a sentence at a time, sits with the short exercises and ahead of the long Writing/Speaking parts it
     * leads into; pronunciation follows the Speaking it serves.
     */
    static final List<DailyTaskKind> KIND_ORDER = List.of(DailyTaskKind.FLASHCARD_REVIEW, DailyTaskKind.DICTATION,
            DailyTaskKind.QUIZ, DailyTaskKind.TRANSLATION, DailyTaskKind.WRITING, DailyTaskKind.SPEAKING,
            DailyTaskKind.PRONUNCIATION, DailyTaskKind.MILESTONE);

    /**
     * @param finished
     *            things the learner worked on today
     * @param candidates
     *            things still outstanding
     */
    public static List<Node> build(List<Finished> finished, List<Candidate> candidates) {
        List<Candidate> ordered = new ArrayList<>(candidates);
        ordered.sort(Comparator.comparingInt(candidate -> KIND_ORDER.indexOf(candidate.kind())));
        return nodes(finished, ordered);
    }

    /**
     * As {@link #build}, keeping the candidates in the order given: the learner's roadmap has already decided what
     * comes first, and sorting by kind would undo it. A target listed twice keeps its first place.
     */
    public static List<Node> buildInPlanOrder(List<Finished> finished, List<Candidate> candidates) {
        Set<String> seen = new HashSet<>();
        List<Candidate> ordered = candidates.stream()
                .filter(candidate -> seen.add(key(candidate.kind(), candidate.targetId(), candidate.partId())))
                .toList();
        return nodes(finished, ordered);
    }

    private static List<Node> nodes(List<Finished> finished, List<Candidate> ordered) {

        Set<String> outstanding = new HashSet<>();
        for (Candidate candidate : ordered) {
            outstanding.add(key(candidate.kind(), candidate.targetId(), candidate.partId()));
        }
        Set<String> doneToday = new HashSet<>();
        for (Finished done : finished) {
            doneToday.add(key(done.kind(), done.targetId(), done.partId()));
        }

        List<Node> nodes = new ArrayList<>();
        int order = 1;

        // A set worked on today that still has cards due is not finished, and showing it twice - once as a tick, once
        // as the next thing to do - would say both. The outstanding entry wins because it carries what is left.
        for (Finished done : finished) {
            if (outstanding.contains(key(done.kind(), done.targetId(), done.partId()))) {
                continue;
            }
            nodes.add(new Node(done.kind(), DailyTaskStatus.COMPLETED, done.targetId(), done.partId(), done.title(),
                    order++, 0, done.unitsDoneToday(), done.completionPercent(), 0));
        }

        for (int i = 0; i < ordered.size(); i++) {
            Candidate candidate = ordered.get(i);
            DailyTaskStatus status = i == 0 ? DailyTaskStatus.CURRENT : DailyTaskStatus.UPCOMING;
            boolean paidToday = doneToday.contains(key(candidate.kind(), candidate.targetId(), candidate.partId()));
            nodes.add(new Node(candidate.kind(), status, candidate.targetId(), candidate.partId(), candidate.title(),
                    order++, candidate.unitsRemaining(), candidate.unitsDoneToday(), candidate.completionPercent(),
                    xpFor(candidate.kind(), candidate.unitsRemaining(), paidToday)));
        }

        return nodes;
    }

    /**
     * What finishing the node actually pays out. Reads the same constants {@link ExperiencePoints} counts with, so the
     * reward a node advertises cannot drift from the reward the learner gets.
     */
    static long xpFor(DailyTaskKind kind, long unitsRemaining) {
        return xpFor(kind, unitsRemaining, false);
    }

    /**
     * @param workedOnToday
     *            the same target is already among today's finished work
     */
    static long xpFor(DailyTaskKind kind, long unitsRemaining, boolean workedOnToday) {
        return switch (kind) {
            case FLASHCARD_REVIEW -> unitsRemaining * ExperiencePoints.FLASHCARD_REVIEW_XP;
            case DICTATION -> unitsRemaining * ExperiencePoints.DICTATION_SENTENCE_XP;
            // Per attempt, not per question: a long quiz is one submission. A Writing/Speaking node is one part,
            // practised in its own attempt, whose handed-in section pays the same rate.
            case QUIZ, WRITING, SPEAKING -> ExperiencePoints.QUIZ_ATTEMPT_XP;
            // A node is one prompt, and a prompt pays once a day: one already recorded and assessed today pays nothing
            // more until tomorrow, however many more takes it gets.
            case PRONUNCIATION -> workedOnToday ? 0 : ExperiencePoints.PRONUNCIATION_PROMPT_XP;
            // Per sentence not yet translated. Those have no graded attempt at all, so none was paid today.
            case TRANSLATION -> unitsRemaining * ExperiencePoints.TRANSLATION_SENTENCE_XP;
            case MILESTONE -> ExperiencePoints.EXAM_ATTEMPT_XP;
        };
    }

    private static String key(DailyTaskKind kind, UUID targetId, UUID partId) {
        return kind.name() + ":" + targetId + ":" + partId;
    }
}
