package com.englow3.grading.service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;

import com.englow3.grading.dto.command.AssignReviewerCommand;
import com.englow3.grading.dto.command.CorrectGradingCommand;
import com.englow3.grading.dto.command.MarkGradingCommand;
import com.englow3.grading.dto.result.ReviewGradingResult;
import com.englow3.grading.entity.AnswerGrading;
import com.englow3.grading.entity.AnswerGradingStatus;
import com.englow3.grading.query.GradingReviewQuery;
import com.englow3.grading.query.GradingReviewQuery.Row;
import com.englow3.grading.repository.AnswerGradingRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

/**
 * The review queue for staff and administrators, addressed by grading id. Reads are limited to what the caller may see;
 * writes go through {@link AnswerGradingService}, which holds the rules.
 * <p>
 * Not transactional itself: each read is one statement, and the recording links are signed after it, outside any
 * transaction. Each write is one {@link AnswerGradingService} transaction followed by a read of the result.
 */
@Service
@RequiredArgsConstructor
public class GradingReviewService {
    private static final Duration AUDIO_LINK = Duration.ofMinutes(10);
    private static final int MAX_SIZE = 100;

    private final GradingReviewQuery query;
    private final AnswerGradingRepository answerGradingRepo;
    private final AnswerGradingService gradingService;
    private final UserDirectory users;
    private final CurrentUser currentUser;
    private final ObjectStorageClient storage;

    @Value("${app.storage.speaking-bucket:speaking}")
    private String speakingBucket;

    /** The staff and administrators a grading can be assigned to. */
    public List<UserDirectory.StaffMember> reviewers() {
        return users.backOfficeUsers();
    }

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
    public Page<ReviewGradingResult> list(String status, int page, int size) {
        AnswerGradingStatus wanted = status(status);
        UUID actor = users.requireCurrentUserId();
        return query.page(actor, isAdmin(), wanted, Math.max(0, page), Math.min(MAX_SIZE, Math.max(1, size)))
                .map(this::result);
    }

    /** One grading, any revision. Refused to a non-administrator it is not in the queue of. */
    public ReviewGradingResult detail(UUID id) {
        Row row = query.find(id, users.requireCurrentUserId(), isAdmin())
                .orElseThrow(() -> new NotFoundException("GRADING_NOT_FOUND", "Grading not found"));
        if (!row.visible()) {
            throw new ForbiddenException("GRADING_NOT_ASSIGNED", "This grading is not in your queue");
        }
        return result(row);
    }

    public ReviewGradingResult assign(UUID id, int revision, UUID expectedAssignee, UUID reviewer, String note) {
        AnswerGrading grading = requireRevision(id, revision);
        gradingService.assignReviewer(new AssignReviewerCommand(grading.getAnswerId(), revision, expectedAssignee,
                reviewer, users.requireCurrentUserId(), note));
        return afterWrite(id);
    }

    public ReviewGradingResult review(UUID id, int revision, String report, String transcript, String note) {
        AnswerGrading grading = requireRevision(id, revision);
        gradingService.markByReviewer(new MarkGradingCommand(grading.getAnswerId(), revision,
                users.requireCurrentUserId(), report, transcript, note));
        return afterWrite(id);
    }

    /** Administrators only. Returns the new revision. */
    public ReviewGradingResult correct(UUID id, int revision, String report, String note) {
        if (!isAdmin()) {
            throw new ForbiddenException("GRADE_CORRECTION_FORBIDDEN",
                    "Only an administrator may correct a completed grade");
        }
        AnswerGrading grading = requireRevision(id, revision);
        UUID correction = gradingService.correct(
                new CorrectGradingCommand(grading.getAnswerId(), revision, users.requireCurrentUserId(), report, note));
        return afterWrite(correction);
    }

    /**
     * The grading the caller addressed, at the revision they were looking at. {@link AnswerGradingService} then checks
     * that revision against the answer's latest, so an older row is refused there as well.
     */
    private AnswerGrading requireRevision(UUID id, int revision) {
        AnswerGrading grading = answerGradingRepo.findById(id)
                .orElseThrow(() -> new NotFoundException("GRADING_NOT_FOUND", "Grading not found"));
        if (grading.getRevision() != revision) {
            throw new ConflictException("GRADE_CHANGED", "The grading changed. Reload and try again");
        }
        return grading;
    }

    /** The caller has just acted on it and the write checked their right to, so nothing is hidden from them. */
    private ReviewGradingResult afterWrite(UUID id) {
        return result(query.find(id, users.requireCurrentUserId(), true)
                .orElseThrow(() -> new NotFoundException("GRADING_NOT_FOUND", "Grading not found")));
    }

    private static AnswerGradingStatus status(String status) {
        if (status == null) {
            return AnswerGradingStatus.NEEDS_REVIEW;
        }
        try {
            return AnswerGradingStatus.valueOf(status);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("GRADING_STATUS_INVALID", "Invalid grading status");
        }
    }

    private boolean isAdmin() {
        return currentUser.hasRole("ADMIN");
    }

    private ReviewGradingResult result(Row row) {
        String audioUrl = row.audioObjectKey() == null ? null
                : storage.presignGet(speakingBucket, row.audioObjectKey(), AUDIO_LINK).toString();
        return new ReviewGradingResult(row.id(), row.answerId(), row.submittedBy(), row.skill(), row.revision(),
                row.status(), row.promptSnapshot(), row.answerText(), audioUrl, row.report(), row.transcript(),
                row.overall(), row.assignedTo(), row.reviewerId(), row.note(), row.createdAt(), row.gradedAt());
    }
}
