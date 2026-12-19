package com.englow3.progress.helper;

import com.englow3.progress.api.ExperiencePointsPolicy;

public final class ExperiencePoints {

    public static final int FLASHCARD_REVIEW_XP = ExperiencePointsPolicy.FLASHCARD_REVIEW_XP;

    public static final int DICTATION_SENTENCE_XP = 5;

    public static final int PRODUCTIVE_ATTEMPT_XP = 20;

    public static final int EXAM_ATTEMPT_XP = 100;

    static final int FIRST_LEVEL_COST_XP = 200;
    static final int LEVEL_COST_GROWTH_XP = 100;

    private ExperiencePoints() {
    }

    public record Activity(long flashcardReviews, long dictationSentences, long examAttempts, long productiveAttempts) {

        public static final Activity NONE = new Activity(0, 0, 0, 0);
    }

    public record Level(int level, long totalXp, long xpIntoLevel, long levelCostXp) {
    }

    public static long totalXp(Activity activity) {
        return activity.flashcardReviews() * FLASHCARD_REVIEW_XP + activity.dictationSentences() * DICTATION_SENTENCE_XP
                + activity.examAttempts() * EXAM_ATTEMPT_XP + activity.productiveAttempts() * PRODUCTIVE_ATTEMPT_XP;
    }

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
