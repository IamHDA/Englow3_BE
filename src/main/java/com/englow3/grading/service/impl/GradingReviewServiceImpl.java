package com.englow3.grading.service.impl;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.PageImpl;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.englow3.grading.api.AnswerGraded;
import com.englow3.grading.dto.command.CorrectGradingCommand;
import com.englow3.grading.dto.result.ReviewGradingResult;
import com.englow3.grading.entity.AnswerGrading;
import com.englow3.grading.entity.AnswerGradingStatus;
import com.englow3.grading.helper.GradingRubric;
import com.englow3.grading.repository.AnswerGradingRepository;
import com.englow3.grading.service.AnswerGradingService;
import com.englow3.grading.service.GradingReviewService;
import com.englow3.shared.error.*;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.user.api.UserDirectory;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class GradingReviewServiceImpl implements GradingReviewService {
    public java.util.List<Reviewer> reviewers() {
        return users.backOfficeUsers().stream().map(v -> new Reviewer(v.id(), v.displayName())).toList();
    }

    private final AnswerGradingRepository gradingRepo;
    private final AnswerGradingService gradingService;
    private final UserDirectory users;
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final ObjectStorageClient storage;
    @Value("${app.storage.speaking-bucket:speaking}")
    private String bucket;

    private boolean admin() {
        return "ADMIN".equals(users.currentRole());
    }

    private UUID assignee(UUID id) {
        return jdbc
                .sql("select reviewer_id from answer_review_assignments where grading_id=:id and released_at is null")
                .param("id", id).query(UUID.class).optional().orElse(null);
    }

    private AnswerGrading require(UUID id, boolean lock) {
        AnswerGrading g = (lock ? gradingRepo.lockById(id) : gradingRepo.findById(id))
                .orElseThrow(() -> new NotFoundException("GRADING_NOT_FOUND", "Grading not found"));
        UUID actor = users.requireCurrentUserId();
        if (!admin() && (actor.equals(g.getSubmittedBy())
                || !(actor.equals(g.getReviewerId()) || g.getStatus() == AnswerGradingStatus.NEEDS_REVIEW
                        && (assignee(id) == null || actor.equals(assignee(id))))))
            throw new ForbiddenException("GRADING_NOT_ASSIGNED", "This grading is assigned to another reviewer");
        return g;
    }

    private ReviewGradingResult view(AnswerGrading g) {
        return new ReviewGradingResult(g.getId(), g.getAnswerId(), g.getSubmittedBy(), g.getSkill().name(),
                g.getRevision(), g.getStatus().name(), g.getPromptSnapshot(), g.getAnswerText(),
                g.getAudioObjectKey() == null ? null
                        : storage.presignGet(bucket, g.getAudioObjectKey(), Duration.ofMinutes(10)).toString(),
                g.getReport(), g.getTranscript(), g.getOverall(), assignee(g.getId()), g.getReviewerId(), g.getNote(),
                g.getCreatedAt(), g.getGradedAt());
    }

    @Transactional(readOnly = true)
    public Page<ReviewGradingResult> list(String status, Pageable page) {
        String state = status == null ? "NEEDS_REVIEW" : status;
        try {
            AnswerGradingStatus.valueOf(state);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("GRADING_STATUS_INVALID", "Invalid grading status");
        }
        UUID actor = users.requireCurrentUserId();
        String condition = "g.status=:status and not exists(select 1 from answer_gradings newer where newer.answer_id=g.answer_id and newer.revision>g.revision)";
        if (!admin())
            condition += " and g.submitted_by<>:actor and (g.reviewer_id=:actor or (g.status='NEEDS_REVIEW' and not exists(select 1 from answer_review_assignments a where a.grading_id=g.id and a.released_at is null and a.reviewer_id<>:actor)))";
        int size = Math.min(100, Math.max(1, page.getPageSize()));
        var count = jdbc.sql("select count(*) from answer_gradings g where " + condition).param("status", state);
        var rows = jdbc
                .sql("select g.id from answer_gradings g where " + condition
                        + " order by g.created_at,g.id limit :size offset :offset")
                .param("status", state).param("size", size).param("offset", page.getOffset());
        if (!admin()) {
            count = count.param("actor", actor);
            rows = rows.param("actor", actor);
        }
        var ids = rows.query(UUID.class).list();
        // One entity batch for the page, rather than loading each grading separately.
        var byId = gradingRepo.findAllById(ids).stream()
                .collect(java.util.stream.Collectors.toMap(AnswerGrading::getId, g -> g));
        return new PageImpl<>(ids.stream().map(byId::get).map(this::view).toList(), page,
                count.query(Long.class).single());
    }

    @Transactional(readOnly = true)
    public ReviewGradingResult detail(UUID id) {
        return view(require(id, false));
    }

    @Transactional
    public ReviewGradingResult assign(UUID id, int revision, UUID expectedAssignee, UUID reviewer, String note) {
        AnswerGrading g = require(id, true);
        if (g.getRevision() != revision || g.getStatus() != AnswerGradingStatus.NEEDS_REVIEW)
            throw new ConflictException("GRADE_CHANGED", "Reload the grading before assigning");
        UUID actor = users.requireCurrentUserId();
        if (!admin() && !actor.equals(reviewer))
            throw new ForbiddenException("ASSIGNMENT_FORBIDDEN", "Only an administrator may assign another reviewer");
        if (reviewer == null || reviewer.equals(g.getSubmittedBy()) || !users.isBackOfficeUser(reviewer))
            throw new BadRequestException("REVIEWER_INVALID", "Choose a different staff member or administrator");
        if (!Objects.equals(expectedAssignee, assignee(id)))
            throw new ConflictException("GRADING_ASSIGNMENT_CHANGED", "The assignment changed; reload");
        if (note == null || note.isBlank() || note.length() > 2000)
            throw new BadRequestException("REVIEW_NOTE_REQUIRED", "Explain the assignment");
        jdbc.sql("update answer_review_assignments set released_at=:at where grading_id=:id and released_at is null")
                .param("at", java.sql.Timestamp.from(clock.instant())).param("id", id).update();
        jdbc.sql(
                "insert into answer_review_assignments(id,grading_id,reviewer_id,assigned_by,note,created_at) values(:key,:id,:reviewer,:by,:note,:at)")
                .param("key", UUID.randomUUID()).param("id", id).param("reviewer", reviewer).param("by", actor)
                .param("note", note.strip()).param("at", java.sql.Timestamp.from(clock.instant())).update();
        return view(g);
    }

    @Transactional
    public ReviewGradingResult review(UUID id, int revision, String report, String transcript, String note) {
        AnswerGrading g = require(id, true);
        if (g.getRevision() != revision)
            throw new ConflictException("GRADE_CHANGED", "Reload the grading before reviewing");
        UUID actor = users.requireCurrentUserId();
        if (!admin() && !actor.equals(assignee(id)))
            throw new ForbiddenException("GRADING_NOT_ASSIGNED", "Claim the grading before reviewing");
        var scored = GradingRubric.validate(mapper, g.getSkill(), report);
        g.completeByReviewer(actor, scored.report(), scored.overall(), transcript, note, clock.instant());
        jdbc.sql("update answer_review_assignments set released_at=:at where grading_id=:id and released_at is null")
                .param("at", java.sql.Timestamp.from(clock.instant())).param("id", id).update();
        events.publishEvent(new AnswerGraded(g.getAnswerId()));
        return view(g);
    }

    @Transactional
    public ReviewGradingResult correct(UUID id, int revision, String report, String note) {
        if (!admin())
            throw new ForbiddenException("GRADE_CORRECTION_FORBIDDEN",
                    "Only an administrator may correct a completed grade");
        AnswerGrading g = require(id, false);
        gradingService.correct(
                new CorrectGradingCommand(g.getAnswerId(), revision, users.requireCurrentUserId(), report, note));
        return view(gradingRepo.findFirstByAnswerIdOrderByRevisionDesc(g.getAnswerId()).orElseThrow());
    }
}
