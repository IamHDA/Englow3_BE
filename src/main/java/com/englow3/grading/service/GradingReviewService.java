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
import com.englow3.grading.dto.command.RequestAiDraftCommand;
import com.englow3.grading.dto.result.ReviewGradingResult;
import com.englow3.grading.entity.AnswerGrading;
import com.englow3.grading.entity.AnswerGradingStatus;
import com.englow3.grading.entity.GradingSkill;
import com.englow3.grading.query.GradingReviewQuery;
import com.englow3.grading.query.GradingReviewQuery.Row;
import com.englow3.grading.repository.AnswerGradingRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.shared.security.Roles;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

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

    @Value("${app.storage.speaking-bucket}")
    private String speakingBucket;

    public List<UserDirectory.StaffMember> reviewers() {
        return users.backOfficeUsers();
    }

    public Page<ReviewGradingResult> list(String status, String skill, int page, int size) {
        AnswerGradingStatus wanted = status(status);
        GradingSkill wantedSkill = skill(skill);
        UUID actor = users.requireCurrentUserId();
        return query
                .page(actor, isAdmin(), wanted, wantedSkill, Math.max(0, page), Math.min(MAX_SIZE, Math.max(1, size)))
                .map(this::result);
    }

    public ReviewGradingResult detail(UUID id) {
        Row row = query.find(id, users.requireCurrentUserId(), isAdmin())
                .orElseThrow(() -> new NotFoundException("Grading not found"));
        if (!row.visible()) {
            throw new ForbiddenException("This grading is not in your queue");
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

    public ReviewGradingResult requestAiDraft(UUID id, int revision) {
        AnswerGrading grading = requireRevision(id, revision);
        gradingService.requestAiDraft(
                new RequestAiDraftCommand(grading.getAnswerId(), revision, users.requireCurrentUserId()));
        return afterWrite(id);
    }

    public ReviewGradingResult correct(UUID id, int revision, String report, String note) {
        if (!isAdmin()) {
            throw new ForbiddenException("Only an administrator may correct a completed grade");
        }
        AnswerGrading grading = requireRevision(id, revision);
        UUID correction = gradingService.correct(
                new CorrectGradingCommand(grading.getAnswerId(), revision, users.requireCurrentUserId(), report, note));
        return afterWrite(correction);
    }

    private AnswerGrading requireRevision(UUID id, int revision) {
        AnswerGrading grading = answerGradingRepo.findById(id)
                .orElseThrow(() -> new NotFoundException("Grading not found"));
        grading.requireRevision(revision);
        return grading;
    }

    private ReviewGradingResult afterWrite(UUID id) {
        return result(query.find(id, users.requireCurrentUserId(), true)
                .orElseThrow(() -> new NotFoundException("Grading not found")));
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

    /** Writing or Speaking narrows the queue; no value keeps both. */
    private static GradingSkill skill(String skill) {
        if (skill == null || skill.isBlank()) {
            return null;
        }
        try {
            return GradingSkill.valueOf(skill);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("GRADING_SKILL_INVALID", "Invalid grading skill");
        }
    }

    private boolean isAdmin() {
        return currentUser.hasRole(Roles.ADMIN);
    }

    private ReviewGradingResult result(Row row) {
        String audioUrl = row.audioObjectKey() == null ? null
                : storage.presignGet(speakingBucket, row.audioObjectKey(), AUDIO_LINK).toString();
        return new ReviewGradingResult(row.id(), row.answerId(), row.submittedBy(), row.skill(), row.revision(),
                row.status(), row.promptSnapshot(), row.answerText(), audioUrl, row.report(), row.transcript(),
                row.overall(), row.assignedTo(), row.reviewerId(), row.note(), row.createdAt(), row.gradedAt(),
                row.aiReport() == null ? null
                        : new ReviewGradingResult.AiDraft(row.aiReport(), row.aiOverall(), row.aiTranscript(),
                                row.aiDraftedAt()));
    }
}
