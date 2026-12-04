package com.englow3.roadmap.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * What the learner's roadmap asks of them now, for the daily path. Plain values only; the roadmap's entities and enums
 * stay inside it.
 */
public interface RoadmapTodayReader {

    /** Empty when the learner has no active roadmap - the daily path then falls back to its own rules. */
    Optional<TodayPlan> today(UUID userId);

    /**
     * @param items
     *            unfinished content of the current stage due by this week of it, required items first, in plan order
     * @param milestone
     *            the stage's closing test once every required item is done; null until then
     */
    record TodayPlan(UUID roadmapId, String stageTitle, int stageOrder, List<TodayItem> items,
            TodayMilestone milestone) {
    }

    /**
     * @param kind
     *            FLASHCARD_SET, DICTATION_LESSON, QUIZ, SPEAKING_PROMPT, TRANSLATION_SET or EXAM_PART
     * @param contentId
     *            the set, lesson, quiz, prompt or translation set; for EXAM_PART the part of the paper to practise
     * @param examId
     *            for EXAM_PART the paper that part belongs to, else null
     * @param skill
     *            what it trains; for an exam part, WRITING or SPEAKING
     */
    record TodayItem(String kind, UUID contentId, UUID examId, String title, String skill, int percentDone,
            int targetPercent) {
    }

    /**
     * @param kind
     *            CERTIFICATE_MOCK (sit {@code examId}) or LEVEL_CHECK (start a level check)
     */
    record TodayMilestone(UUID milestoneId, String kind, UUID examId) {
    }
}
