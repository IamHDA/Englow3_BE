package com.englow3.progress.helper;

import com.englow3.progress.api.ExperiencePointsPolicy;

/**
 * The experience counter and level shown on the daily path.
 * <p>
 * Derived from activity rather than stored in a ledger, and that is the point: there is no table to drift, no writer to
 * forget an increment, and no way for the counter to disagree with the work it is counting. Recomputing it is a handful
 * of counts.
 * <p>
 * Points are awarded for work done, never for being right. A learner who answers ten cards wrong did ten cards of work,
 * and paying out for correctness would turn this into a second, worse score - the real scores already live on the quiz
 * and exam results. The weights are proportional to effort, not to merit.
 */
public final class ExperiencePoints {

    /** One card rated in a review session. */
    public static final int FLASHCARD_REVIEW_XP = ExperiencePointsPolicy.FLASHCARD_REVIEW_XP;

    /** One dictation sentence transcribed - typing a whole line is more work than rating a card. */
    public static final int DICTATION_SENTENCE_XP = 5;

    /** One quiz submitted, whatever the score. */
    public static final int QUIZ_ATTEMPT_XP = 20;

    /** One exam attempt scored. A full paper is an hour or more, so it is worth a session of anything else. */
    public static final int EXAM_ATTEMPT_XP = 100;

    /**
     * One pronunciation prompt with an assessed recording, once per prompt per day. Paid per prompt-day rather than per
     * recording so that saying the same sentence thirty times in a row pays once: the second take is practice, but the
     * counter would otherwise reward the button, not the work.
     */
    public static final int PRONUNCIATION_PROMPT_XP = 10;

    /**
     * One translation sentence with a graded attempt, once per sentence per day. A translation attempt is one sentence,
     * not a set: composing a sentence is more than transcribing one ({@link #DICTATION_SENTENCE_XP}) and less than a
     * whole quiz ({@link #QUIZ_ATTEMPT_XP}). Paid per sentence-day for the same reason as pronunciation - re-submitting
     * a sentence is a new attempt, and each would otherwise pay. Re-grading never adds an attempt, so it never pays.
     */
    public static final int TRANSLATION_SENTENCE_XP = 10;

    /**
     * What the first level costs, and how much more each level costs than the one before. Linear growth rather than
     * exponential: the point is to keep the next level in sight, and a curve that doubles puts level 10 out of reach of
     * anyone who is not already studying daily.
     */
    static final int FIRST_LEVEL_COST_XP = 200;
    static final int LEVEL_COST_GROWTH_XP = 100;

    private ExperiencePoints() {
    }

    /**
     * Units of work done, as counted from the activity tables. Productive: Writing/Speaking hand-ins, paid at the quiz
     * rate. {@code pronunciationPrompts} and {@code translationSentences} are distinct prompt-days and sentence-days.
     */
    public record Activity(long flashcardReviews, long dictationSentences, long quizAttempts, long examAttempts,
            long productiveAttempts, long pronunciationPrompts, long translationSentences) {
        public Activity(long flashcardReviews, long dictationSentences, long quizAttempts, long examAttempts) {
            this(flashcardReviews, dictationSentences, quizAttempts, examAttempts, 0);
        }

        public Activity(long flashcardReviews, long dictationSentences, long quizAttempts, long examAttempts,
                long productiveAttempts) {
            this(flashcardReviews, dictationSentences, quizAttempts, examAttempts, productiveAttempts, 0, 0);
        }

        public static final Activity NONE = new Activity(0, 0, 0, 0);
    }

    /**
     * @param level
     *            starts at 1, so a learner who has done nothing is level 1 rather than level 0
     * @param xpIntoLevel
     *            points earned since reaching this level
     * @param levelCostXp
     *            points needed to leave it
     */
    public record Level(int level, long totalXp, long xpIntoLevel, long levelCostXp) {
    }

    public static long totalXp(Activity activity) {
        return activity.flashcardReviews() * FLASHCARD_REVIEW_XP + activity.dictationSentences() * DICTATION_SENTENCE_XP
                + activity.quizAttempts() * QUIZ_ATTEMPT_XP + activity.examAttempts() * EXAM_ATTEMPT_XP
                + activity.productiveAttempts() * QUIZ_ATTEMPT_XP
                + activity.pronunciationPrompts() * PRONUNCIATION_PROMPT_XP
                + activity.translationSentences() * TRANSLATION_SENTENCE_XP;
    }

    /** Walks the curve rather than inverting it: the arithmetic is obvious at a glance and levels are small numbers. */
    public static Level levelFor(long totalXp) {
        int level = 1;
        long remaining = Math.max(totalXp, 0);
        long cost = FIRST_LEVEL_COST_XP;

        while (remaining >= cost) {
            remaining -= cost;
            level++;
            cost += LEVEL_COST_GROWTH_XP;
        }

        return new Level(level, Math.max(totalXp, 0), remaining, cost);
    }
}
