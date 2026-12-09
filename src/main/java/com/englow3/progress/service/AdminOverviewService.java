package com.englow3.progress.service;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.progress.dto.result.AdminOverviewResult;
import com.englow3.progress.dto.result.AdminOverviewResult.ContentKindCounts;
import com.englow3.progress.query.AdminOverviewQuery;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AdminOverviewService {

    static final int PERIOD_DAYS = 7;

    private final AdminOverviewQuery overviewQuery;
    private final Clock clock;

    @Transactional(readOnly = true)
    public AdminOverviewResult overview() {
        List<ContentKindCounts> content = overviewQuery.contentCounts().stream()
                .map(row -> new ContentKindCounts(row.kind(), row.drafts(), row.pendingReview(), row.published()))
                .toList();
        long pending = content.stream().mapToLong(ContentKindCounts::pendingReview).sum();

        AdminOverviewQuery.Activity activity = overviewQuery
                .activitySince(clock.instant().minus(PERIOD_DAYS, ChronoUnit.DAYS));

        return new AdminOverviewResult(content, pending, activity.learners(), activity.newLearners(),
                activity.activeLearners(), activity.cardReviews(), activity.dictationSentences(),
                activity.examsSubmitted(), PERIOD_DAYS);
    }
}
