package com.englow3.progress.helper;

import java.util.ArrayList;
import java.util.List;

import com.englow3.progress.entity.DailyQuestKind;

public final class DailyQuests {

    static final int DAILY_SENTENCE_GOAL = 10;

    public static final int WEEK_DAYS = 7;

    private DailyQuests() {
    }

    public record TodayActivity(long cardsReviewedToday, long cardsDueNow, long sentencesTypedToday,
            long studyDaysThisWeek) {
    }

    public record Quest(DailyQuestKind kind, long progress, long target) {

        public static Quest of(DailyQuestKind kind, long progress, long target) {
            return new Quest(kind, Math.min(Math.max(progress, 0), target), target);
        }

        public boolean completed() {
            return progress >= target;
        }
    }

    public static List<Quest> forToday(TodayActivity activity) {
        List<Quest> quests = new ArrayList<>();

        long reviewTarget = activity.cardsReviewedToday() + activity.cardsDueNow();
        if (reviewTarget > 0) {
            quests.add(Quest.of(DailyQuestKind.REVIEW_DUE_CARDS, activity.cardsReviewedToday(), reviewTarget));
        }

        quests.add(Quest.of(DailyQuestKind.TYPE_SENTENCES, activity.sentencesTypedToday(), DAILY_SENTENCE_GOAL));
        quests.add(Quest.of(DailyQuestKind.PRACTISE_EVERY_DAY, activity.studyDaysThisWeek(), WEEK_DAYS));

        return quests;
    }
}
