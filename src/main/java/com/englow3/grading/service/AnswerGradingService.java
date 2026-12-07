package com.englow3.grading.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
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
import com.englow3.grading.entity.AnswerGradingStatus;
import com.englow3.grading.entity.AnswerReviewAssignment;
import com.englow3.grading.entity.GradingSkill;
import com.englow3.grading.helper.GradingRubric;
import com.englow3.grading.repository.AnswerGradingRepository;
import com.englow3.grading.repository.AnswerReviewAssignmentRepository;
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
public class AnswerGradingService implements AnswerGrader {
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
    @Value("${app.grading.automatic-writing:true}")
    private boolean automaticWriting;
    @Value("${app.grading.automatic-speaking:true}")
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
        if (automatic(skill) && allowanceLeft(request.submittedBy())) {
            queue.enqueueAnswerGrading(grading.getId(), payload(grading), "grading:" + grading.getId(), "productive-v1",
                    request.submittedBy());
        } else {
            grading.sendToReview();
        }
        answerGradingRepo.save(grading);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean canAfford(UUID userId, String skill, int answers) {
        return !automatic(GradingSkill.valueOf(skill)) || queue.remainingDailyAllowance(userId) >= answers;
    }

    /** Under the learner's budget lock, so two hand-ins or another AI feature cannot both take the last call. */
    private boolean allowanceLeft(UUID userId) {
        queue.lockBudget(userId);
        return queue.hasDailyAllowance(userId);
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

    /**
     * The AI's result for a grading. Safe to repeat, and ignored when the grading is no longer waiting for the AI.
     * Publishes {@code AnswerGraded} when it is recorded.
     */
    @Transactional
    public void recordResult(UUID gradingId, String report, String transcript) {
        answerGradingRepo.lockById(gradingId).ifPresent(grading -> {
            GradingRubric.Scored scored = GradingRubric.validate(mapper, grading.getSkill(), report);
            if (grading.completeByAi(scored.report(), scored.overall(), transcript, clock.instant())) {
                events.publishEvent(new AnswerGraded(grading.getAnswerId()));
            }
        });
    }

    /**
     * The AI gave up on a grading, so it goes to a person. Safe to repeat, and ignored when the grading is no longer
     * waiting for the AI.
     */
    @Transactional
    public void fail(UUID gradingId) {
        answerGradingRepo.lockById(gradingId).ifPresent(AnswerGrading::fail);
    }

    /**
     * An administrator's correction of the latest, completed grading of an answer. Who may do this is for the caller to
     * decide. Publishes {@code AnswerGraded}.
     *
     * @return the id of the new grading, the answer's latest revision
     */
    @Transactional
    public UUID correct(CorrectGradingCommand command) {
        AnswerGrading latest = lockLatest(command.answerId());
        requireRevision(latest, command.expectedRevision());
        GradingRubric.Scored scored = GradingRubric.validate(mapper, latest.getSkill(), command.report());
        AnswerGrading correction = latest.correct(command.correctedBy(), scored.report(), scored.overall(),
                command.note(), clock.instant());
        answerGradingRepo.save(correction);
        events.publishEvent(new AnswerGraded(correction.getAnswerId()));
        return correction.getId();
    }

    private boolean automatic(GradingSkill skill) {
        return aiEnabled && (skill == GradingSkill.WRITING ? automaticWriting : automaticSpeaking);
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

    /**
     * Hands the latest grading of an answer to a person when the AI has not answered it or gave up on it. Who may ask
     * is for the caller to decide.
     */
    @Transactional
    public void sendToReview(UUID answerId) {
        lockLatest(answerId).sendToReview();
    }

    /**
     * Hands a grading waiting for a person to a staff member or administrator: an administrator to anyone, staff only
     * to themselves and only a grading they may see in the queue. Refused when the grading moved on (revision or
     * status), or when it is not held by who the caller expected. An earlier assignment ends and stays as history;
     * assigning it to who already holds it changes nothing.
     */
    @Transactional
    public void assignReviewer(AssignReviewerCommand command) {
        boolean admin = currentUser.hasRole("ADMIN");
        if (!admin && !currentUser.hasRole("STAFF")) {
            throw new ForbiddenException("ACCESS_DENIED", "Back-office access required");
        }
        AnswerGrading grading = lockLatest(command.answerId());
        Optional<AnswerReviewAssignment> held = answerReviewAssignmentRepo
                .findByGradingIdAndEndedAtIsNull(grading.getId());
        UUID holder = held.map(AnswerReviewAssignment::getReviewerId).orElse(null);
        if (!admin && !inQueueOf(command.assignedBy(), grading, held.isPresent(), holder)) {
            throw new ForbiddenException("GRADING_NOT_ASSIGNED", "This grading is not yours to assign");
        }
        if (grading.getRevision() != command.expectedRevision()
                || grading.getStatus() != AnswerGradingStatus.NEEDS_REVIEW) {
            throw new ConflictException("GRADE_CHANGED", "The grading changed. Reload and try again");
        }
        UUID reviewerId = command.reviewerId();
        if (reviewerId == null) {
            throw new BadRequestException("REVIEWER_INVALID", "Choose a staff member or administrator");
        }
        if (!admin && !reviewerId.equals(command.assignedBy())) {
            throw new ForbiddenException("ASSIGNMENT_FORBIDDEN", "Only an administrator may assign another reviewer");
        }
        if (reviewerId.equals(grading.getSubmittedBy()) || !users.isBackOfficeUser(reviewerId)) {
            throw new BadRequestException("REVIEWER_INVALID", "Choose a different staff member or administrator");
        }
        if (!Objects.equals(command.expectedAssignee(), holder)) {
            throw new ConflictException("GRADING_ASSIGNMENT_CHANGED", "The assignment changed. Reload and try again");
        }
        if (held.isPresent() && reviewerId.equals(holder)) {
            return;
        }
        Instant now = clock.instant();
        AnswerReviewAssignment assignment = AnswerReviewAssignment.assign(grading, reviewerId, command.assignedBy(),
                command.note(), now);
        held.ifPresent(previous -> {
            previous.end(now);
            // The old row must stop being active before the new one is inserted, or the unique index refuses it.
            answerReviewAssignmentRepo.saveAndFlush(previous);
        });
        answerReviewAssignmentRepo.save(assignment);
    }

    /**
     * Whether staff (not an administrator) see this grading in the review queue: never their own answer; otherwise the
     * grading they hold or marked, or a waiting grading nobody holds whose prompt they wrote.
     * {@code GradingReviewQuery} states the same rule in SQL; change them together.
     */
    private static boolean inQueueOf(UUID actor, AnswerGrading grading, boolean assigned, UUID holder) {
        return !actor.equals(grading.getSubmittedBy()) && (actor.equals(holder) || actor.equals(grading.getReviewerId())
                || (grading.getStatus() == AnswerGradingStatus.NEEDS_REVIEW && !assigned
                        && actor.equals(grading.getPromptAuthorId())));
    }

    /**
     * A person's marking of a grading waiting for one. The assigned reviewer may mark it; when nobody is assigned, the
     * prompt's author may; an administrator may mark any. Nobody marks their own answer. Ends the assignment and
     * publishes {@code AnswerGraded}.
     */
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
            throw new ForbiddenException("GRADING_NOT_ASSIGNED", "This grading is not yours to mark");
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
