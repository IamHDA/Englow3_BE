package com.englow3.progress.dto.result;

import java.util.List;

/**
 * What the administrator's overview shows.
 *
 * @param content
 *            one entry per kind of content - flashcard sets, dictation lessons, exams, and the Writing and Speaking
 *            questions in exams
 * @param periodDays
 *            the window the activity figures cover
 */
public record AdminOverviewResult(List<ContentKindCounts> content, long pendingReviewTotal, long learners,
        long newLearners, long activeLearners, long cardReviews, long dictationSentences, long examsSubmitted,
        int periodDays) {

    public record ContentKindCounts(String kind, long drafts, long pendingReview, long published) {
    }
}
