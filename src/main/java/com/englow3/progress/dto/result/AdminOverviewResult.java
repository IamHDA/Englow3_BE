package com.englow3.progress.dto.result;

import java.util.List;

public record AdminOverviewResult(List<ContentKindCounts> content, long pendingReviewTotal, long learners,
        long newLearners, long activeLearners, long cardReviews, long dictationSentences, long examsSubmitted,
        int periodDays) {

    public record ContentKindCounts(String kind, long drafts, long pendingReview, long published) {
    }
}
