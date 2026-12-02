package com.englow3.grading.service;

import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;

import com.englow3.grading.dto.result.ReviewGradingResult;
import com.englow3.user.api.UserDirectory;

/**
 * The review queue for staff and administrators, addressed by grading id. Reads are limited to what the caller may see;
 * writes go through {@link AnswerGradingService}, which holds the rules.
 */
public interface GradingReviewService {

    /** The staff and administrators a grading can be assigned to. */
    List<UserDirectory.StaffMember> reviewers();

    /**
     * The latest gradings in a status, oldest first.
     *
     * @param status
     *            a grading status; null means {@code NEEDS_REVIEW}
     * @param page
     *            zero-based; below zero reads as 0
     * @param size
     *            kept within 1 and 100
     */
    Page<ReviewGradingResult> list(String status, int page, int size);

    /** One grading, any revision. Refused to a non-administrator it is not in the queue of. */
    ReviewGradingResult detail(UUID id);

    ReviewGradingResult assign(UUID id, int revision, UUID expectedAssignee, UUID reviewer, String note);

    ReviewGradingResult review(UUID id, int revision, String report, String transcript, String note);

    /** Administrators only. Returns the new revision. */
    ReviewGradingResult correct(UUID id, int revision, String report, String note);
}
