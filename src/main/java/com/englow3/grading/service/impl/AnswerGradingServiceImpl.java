package com.englow3.grading.service.impl;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.ai.api.AiJobQueue;
import com.englow3.grading.api.AnswerGraded;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.grading.dto.command.AssignReviewerCommand;
import com.englow3.grading.dto.command.CorrectGradingCommand;
import com.englow3.grading.dto.command.MarkGradingCommand;
import com.englow3.grading.entity.AnswerGrading;
import com.englow3.grading.entity.AnswerReviewAssignment;
import com.englow3.grading.entity.GradingSkill;
import com.englow3.grading.helper.GradingRubric;
import com.englow3.grading.repository.AnswerGradingRepository;
import com.englow3.grading.repository.AnswerReviewAssignmentRepository;
import com.englow3.grading.service.AnswerGradingService;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.user.api.UserDirectory;
import tools.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AnswerGradingServiceImpl implements AnswerGrader, AnswerGradingService {
    private final AnswerGradingRepository answerGradingRepo;
    private final AiJobQueue queue;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final AnswerReviewAssignmentRepository answerReviewAssignmentRepo;
    private final UserDirectory users;
    private final CurrentUser currentUser;

    @Value("${app.ai.enabled:false}")
    private boolean aiEnabled;
    @Value("${app.assessment.automatic-writing:false}")
    private boolean automaticWriting;
    @Value("${app.assessment.automatic-speaking:false}")
    private boolean automaticSpeaking;

    @Override
    @Transactional
    public void request(Request request) {
        if (answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(request.answerId()).isPresent()) {
            return;
        }
        GradingSkill skill = GradingSkill.valueOf(request.skill());
        AnswerGrading grading = AnswerGrading.request(request.answerId(), request.submittedBy(),
                request.promptAuthorId(), skill, request.promptSnapshot(), request.answerText(),
                request.audioObjectKey(), clock.instant());
        if (automatic(skill) && hasAllowance(request.submittedBy())) {
            queue.enqueueAnswerGrading(grading.getId(), payload(grading), "grading:" + grading.getId(), "productive-v1",
                    request.submittedBy());
        } else {
            grading.sendToReview();
        }
        answerGradingRepo.save(grading);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Grading> current(Collection<UUID> answerIds) {
        if (answerIds.isEmpty()) {
            return List.of();
        }
        return answerGradingRepo.findByAnswerIdIn(answerIds).stream()
                .collect(Collectors.toMap(AnswerGrading::getAnswerId, Function.identity(),
                        BinaryOperator.maxBy(Comparator.comparingInt(AnswerGrading::getRevision))))
                .values().stream().map(this::grading).toList();
    }

    @Override
    @Transactional
    public void recordResult(UUID gradingId, String report, String transcript) {
        answerGradingRepo.lockById(gradingId).ifPresent(grading -> {
            GradingRubric.Scored scored = GradingRubric.validate(mapper, grading.getSkill(), report);
            if (grading.completeByAi(scored.report(), scored.overall(), transcript, clock.instant())) {
                events.publishEvent(new AnswerGraded(grading.getAnswerId()));
            }
        });
    }

    @Override
    @Transactional
    public void fail(UUID gradingId, String code) {
        answerGradingRepo.lockById(gradingId).ifPresent(grading -> grading.fail(code));
    }

    @Override
    @Transactional
    public void correct(CorrectGradingCommand command) {
        AnswerGrading latest = answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(command.answerId())
                .orElseThrow(() -> new NotFoundException("GRADING_NOT_FOUND", "The answer has no grading"));
        if (latest.getRevision() != command.expectedRevision()) {
            throw new ConflictException("GRADE_CHANGED", "The grading changed. Reload before correcting");
        }
        GradingRubric.Scored scored = GradingRubric.validate(mapper, latest.getSkill(), command.report());
        AnswerGrading correction = latest.correct(command.correctedBy(), scored.report(), scored.overall(),
                command.note(), clock.instant());
        answerGradingRepo.save(correction);
        events.publishEvent(new AnswerGraded(correction.getAnswerId()));
    }

    private boolean automatic(GradingSkill skill) {
        return aiEnabled && (skill == GradingSkill.WRITING ? automaticWriting : automaticSpeaking);
    }

    /**
     * A learner whose allowance is spent is not refused: the answer goes to a person, so handing in never fails for it.
     * Checked under the budget lock so the allowance seen here is still there when the job is queued.
     */
    private boolean hasAllowance(UUID learnerId) {
        queue.lockBudget(learnerId);
        return queue.hasDailyAllowance(learnerId);
    }

    private String payload(AnswerGrading grading) {
        var payload = mapper.createObjectNode();
        payload.put("gradingId", grading.getId().toString());
        payload.put("skill", grading.getSkill().name());
        payload.put("promptSnapshot", grading.getPromptSnapshot());
        payload.put("answerText", grading.getAnswerText());
        payload.put("objectKey", grading.getAudioObjectKey());
        return payload.toString();
    }

    @Override
    @Transactional
    public void sendToReview(UUID answerId) {
        lockLatest(answerId).sendToReview();
    }

    @Override
    @Transactional
    public void assignReviewer(AssignReviewerCommand command) {
        if (!currentUser.hasRole("ADMIN")) {
            throw new ForbiddenException("ACCESS_DENIED", "Administrator access required");
        }
        if (!users.isBackOfficeUser(command.reviewerId())) {
            throw new BadRequestException("REVIEWER_NOT_AVAILABLE", "Choose an active staff member or administrator");
        }
        AnswerGrading grading = lockLatest(command.answerId());
        requireRevision(grading, command.expectedRevision());
        Optional<AnswerReviewAssignment> held = answerReviewAssignmentRepo
                .findByGradingIdAndEndedAtIsNull(grading.getId());
        if (held.isPresent() && command.reviewerId().equals(held.get().getReviewerId())) {
            return;
        }
        Instant now = clock.instant();
        AnswerReviewAssignment assignment = AnswerReviewAssignment.assign(grading, command.reviewerId(),
                command.assignedBy(), command.note(), now);
        held.ifPresent(previous -> {
            previous.end(now);
            // The old row must stop being active before the new one is inserted, or the unique index refuses it.
            answerReviewAssignmentRepo.saveAndFlush(previous);
        });
        answerReviewAssignmentRepo.save(assignment);
    }

    @Override
    @Transactional
    public void markByReviewer(MarkGradingCommand command) {
        boolean admin = currentUser.hasRole("ADMIN");
        if (!admin && !currentUser.hasRole("STAFF")) {
            throw new ForbiddenException("ACCESS_DENIED", "Back-office access required");
        }
        AnswerGrading grading = lockLatest(command.answerId());
        requireRevision(grading, command.expectedRevision());
        Optional<AnswerReviewAssignment> held = answerReviewAssignmentRepo
                .findByGradingIdAndEndedAtIsNull(grading.getId());
        UUID responsible = held.isPresent() ? held.get().getReviewerId() : grading.getPromptAuthorId();
        if (!admin && !command.reviewerId().equals(responsible)) {
            throw new ForbiddenException("SUBMISSION_NOT_ASSIGNED", "This submission is not yours to mark");
        }
        GradingRubric.Scored scored = GradingRubric.validate(mapper, grading.getSkill(), command.report());
        Instant now = clock.instant();
        grading.completeByReviewer(command.reviewerId(), scored.report(), scored.overall(), command.transcript(),
                command.note(), now);
        held.ifPresent(assignment -> assignment.end(now));
        events.publishEvent(new AnswerGraded(grading.getAnswerId()));
    }

    private AnswerGrading lockLatest(UUID answerId) {
        return answerGradingRepo.lockLatestByAnswerId(answerId)
                .orElseThrow(() -> new NotFoundException("GRADING_NOT_FOUND", "The answer has no grading"));
    }

    private static void requireRevision(AnswerGrading grading, int expectedRevision) {
        if (grading.getRevision() != expectedRevision) {
            throw new ConflictException("GRADE_CHANGED", "The grading changed. Reload and try again");
        }
    }

    private Grading grading(AnswerGrading grading) {
        return new Grading(grading.getAnswerId(), grading.getRevision(), grading.getStatus().name(),
                grading.getOverall(), grading.getReport(), grading.getTranscript(), grading.getGradedAt());
    }
}
