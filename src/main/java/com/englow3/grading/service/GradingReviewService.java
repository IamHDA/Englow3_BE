package com.englow3.grading.service;

import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import com.englow3.grading.dto.result.ReviewGradingResult;

public interface GradingReviewService {
    record Reviewer(UUID id, String displayName) {
    }

    java.util.List<Reviewer> reviewers();

    Page<ReviewGradingResult> list(String status, Pageable page);

    ReviewGradingResult detail(UUID id);

    ReviewGradingResult assign(UUID id, int revision, UUID expectedAssignee, UUID reviewer, String note);

    ReviewGradingResult review(UUID id, int revision, String report, String transcript, String note);

    ReviewGradingResult correct(UUID id, int revision, String report, String note);
}
