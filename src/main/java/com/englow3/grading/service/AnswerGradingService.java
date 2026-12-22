package com.englow3.grading.service;

import java.time.Clock;
import java.time.Duration;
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
import com.englow3.grading.dto.command.RequestAiDraftCommand;
import com.englow3.grading.entity.AnswerGrading;
import com.englow3.grading.entity.AnswerGradingStatus;
import com.englow3.grading.entity.AnswerReviewAssignment;
import com.englow3.grading.entity.GradingSkill;
import com.englow3.grading.helper.GradingRubric;
import com.englow3.grading.query.GradingReviewQuery;
import com.englow3.grading.repository.AnswerGradingRepository;
import com.englow3.grading.repository.AnswerReviewAssignmentRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.shared.security.Roles;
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
    private final GradingReviewQuery reviewQuery;

    /** A grading younger than this may still be on its way into the queue, so the backfill leaves it alone. */
    private static final Duration BACKFILL_MIN_AGE = Duration.ofMinutes(2);

    @Value("${app.ai.queue-scope}")
    private String queueScope;
    @Value("${app.ai.enabled}")
    private boolean aiEnabled;
    @Value("${app.grading.automatic-writing}")
    private boolean automaticWriting;
    @Value("${app.grading.automatic-speaking}")
    private boolean automaticSpeaking;
    @Value("${app.grading.ai-requires-review}")
    private boolean aiRequiresReview;

    @Override
    @Transactional
    public void request(Request request) {
        // ------------- [1]. Grade each answer only once -------------
        if (answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(request.answerId()).isPresent()) {
            return;
        }
        // ------------- [2]. Create the grading -------------
        GradingSkill skill = GradingSkill.valueOf(request.skill());
        AnswerGrading grading = AnswerGrading.request(request.answerId(), request.submittedBy(),
                request.promptAuthorId(), skill, request.promptSnapshot(), request.answerText(),
                request.audioObjectKey(), clock.instant());
        if (request.aiFinal()) {
            grading.letTheAiDecide();
        }
        // ------------- [3]. Queue it for the AI while the allowance lasts, otherwise send it to a person -------------
        if (marksOnItsOwn(skill, grading.isAiFinal()) && allowanceLeft(request.submittedBy())) {
            queue.enqueueAnswerGrading(grading.getId(), payload(grading), "grading:" + grading.getId(), "productive-v1",
                    request.submittedBy());
        } else {
            grading.sendToReview();
        }
        answerGradingRepo.save(grading);
    }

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

    @Transactional
    public void recordResult(UUID gradingId, String report, String transcript) {
        answerGradingRepo.lockById(gradingId).ifPresent(grading -> {
            GradingRubric.Scored scored = GradingRubric.parseScored(mapper, grading.getSkill(), report);
            if ((aiRequiresReview && !grading.isAiFinal()) || grading.getStatus() == AnswerGradingStatus.NEEDS_REVIEW) {
                // The AI only proposes: a teacher confirms it before the learner sees a mark. A practice answer
                // is the exception, unless it already went to a teacher.
                grading.draftByAi(scored.report(), scored.overall(), transcript, clock.instant());
            } else if (grading.completeByAi(scored.report(), scored.overall(), transcript, clock.instant())) {
                events.publishEvent(new AnswerGraded(grading.getAnswerId()));
            }
        });
    }

    @Transactional
    public void fail(UUID gradingId) {
        answerGradingRepo.lockById(gradingId).ifPresent(AnswerGrading::fail);
    }

    @Transactional
    public UUID correct(CorrectGradingCommand command) {
        AnswerGrading latest = lockLatest(command.answerId());
        latest.requireRevision(command.expectedRevision());
        GradingRubric.Scored scored = GradingRubric.parseScored(mapper, latest.getSkill(), command.report());
        AnswerGrading correction = latest.correct(command.correctedBy(), scored.report(), scored.overall(),
                command.note(), clock.instant());
        answerGradingRepo.save(correction);
        events.publishEvent(new AnswerGraded(correction.getAnswerId()));
        return correction.getId();
    }

    /**
     * Whether an answer goes to the AI without anyone asking. A practice answer does whenever the AI is on: the learner
     * is waiting for its mark, and the per-skill switches decide only what a full sitting does.
     */
    private boolean marksOnItsOwn(GradingSkill skill, boolean practice) {
        return aiEnabled && (practice || (skill == GradingSkill.WRITING ? automaticWriting : automaticSpeaking));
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

    @Transactional
    public void sendToReview(UUID answerId) {
        lockLatest(answerId).sendToReview();
    }

    @Transactional
    public void assignReviewer(AssignReviewerCommand command) {
        // ------------- [1]. Back office only -------------
        Roles.requireBackOffice(currentUser);
        boolean admin = currentUser.hasRole(Roles.ADMIN);
        // ------------- [2]. Lock the grading and see who holds it -------------
        AnswerGrading grading = lockLatest(command.answerId());
        Optional<AnswerReviewAssignment> held = answerReviewAssignmentRepo
                .findByGradingIdAndEndedAtIsNull(grading.getId());
        UUID holder = held.map(AnswerReviewAssignment::getReviewerId).orElse(null);
        // ------------- [3]. Check the caller may assign it and nothing changed meanwhile -------------
        if (!admin && !inQueueOf(command.assignedBy(), grading, held.isPresent(), holder)) {
            throw new ForbiddenException("This grading is not yours to assign");
        }
        grading.requireAssignableAt(command.expectedRevision());
        // ------------- [4]. Check the chosen reviewer -------------
        UUID reviewerId = command.reviewerId();
        if (reviewerId == null) {
            throw new BadRequestException("REVIEWER_INVALID", "Choose a staff member or administrator");
        }
        if (!admin && !reviewerId.equals(command.assignedBy())) {
            throw new ForbiddenException("Only an administrator may assign another reviewer");
        }
        if (reviewerId.equals(grading.getSubmittedBy()) || !users.isBackOfficeUser(reviewerId)) {
            throw new BadRequestException("REVIEWER_INVALID", "Choose a different staff member or administrator");
        }
        // ------------- [5]. The caller must see the current holder -------------
        if (!Objects.equals(command.expectedAssignee(), holder)) {
            throw new ConflictException("CONTENT_CHANGED", "The assignment changed. Reload and try again");
        }
        if (held.isPresent() && reviewerId.equals(holder)) {
            return;
        }
        // ------------- [6]. End the previous assignment and save the new one -------------
        Instant now = clock.instant();
        AnswerReviewAssignment assignment = AnswerReviewAssignment.assign(grading, reviewerId, command.assignedBy(),
                command.note(), now);
        held.ifPresent(previous -> {
            previous.end(now);
            answerReviewAssignmentRepo.saveAndFlush(previous);
        });
        answerReviewAssignmentRepo.save(assignment);
    }

    /**
     * Whether the caller may take or hand over this grading: they hold it, or nobody does and it waits for a person.
     */
    private static boolean inQueueOf(UUID actor, AnswerGrading grading, boolean assigned, UUID holder) {
        return !actor.equals(grading.getSubmittedBy()) && (actor.equals(holder) || actor.equals(grading.getReviewerId())
                || (grading.getStatus() == AnswerGradingStatus.NEEDS_REVIEW && !assigned));
    }

    @Transactional
    public void markByReviewer(MarkGradingCommand command) {
        // ------------- [1]. Back office only -------------
        Roles.requireBackOffice(currentUser);
        boolean admin = currentUser.hasRole(Roles.ADMIN);
        // ------------- [2]. Lock the grading and check the caller is responsible for it -------------
        AnswerGrading grading = lockLatest(command.answerId());
        grading.requireRevision(command.expectedRevision());
        Optional<AnswerReviewAssignment> held = answerReviewAssignmentRepo
                .findByGradingIdAndEndedAtIsNull(grading.getId());
        UUID responsible = held.isPresent() ? held.get().getReviewerId() : grading.getPromptAuthorId();
        if (!admin && !command.reviewerId().equals(responsible)) {
            throw new ForbiddenException("This grading is not yours to mark");
        }
        // ------------- [3]. Validate the report and complete the grading -------------
        GradingRubric.Scored scored = GradingRubric.parseScored(mapper, grading.getSkill(), command.report());
        Instant now = clock.instant();
        grading.completeByReviewer(command.reviewerId(), scored.report(), scored.overall(), command.transcript(),
                command.note(), now);
        held.ifPresent(assignment -> assignment.end(now));
        events.publishEvent(new AnswerGraded(grading.getAnswerId()));
    }

    /** The gradings the AI should still draft: waiting for a person, no draft, nobody holds them, never queued. */
    @Transactional(readOnly = true)
    public List<UUID> gradingsMissingDraft(int limit) {
        if (!aiEnabled) {
            return List.of();
        }
        return reviewQuery.awaitingFirstDraft(queueScope, clock.instant().minus(BACKFILL_MIN_AGE), limit);
    }

    /**
     * Offers one such grading to the AI, as if it had been handed in now. Does nothing when the automatic grading of
     * its skill is off, a teacher has taken it, or its learner's daily allowance is spent. The key carries the queue,
     * so a grading is offered once per queue and a failed draft is never tried again for ever.
     */
    @Transactional
    public boolean draftMissing(UUID gradingId) {
        // ------------- [1]. Lock it and check it still waits for a first draft -------------
        AnswerGrading grading = answerGradingRepo.lockById(gradingId).orElse(null);
        if (grading == null || !grading.awaitsAiDraft() || !marksOnItsOwn(grading.getSkill(), grading.isAiFinal())) {
            return false;
        }
        // ------------- [2]. A teacher who holds it marks it by hand, or asks for the draft herself -------------
        if (answerReviewAssignmentRepo.findByGradingIdAndEndedAtIsNull(gradingId).isPresent()) {
            return false;
        }
        // ------------- [3]. Spend the learner's allowance, as a draft asked for at hand-in would -------------
        if (!allowanceLeft(grading.getSubmittedBy())) {
            return false;
        }
        queue.enqueueAnswerGrading(gradingId, payload(grading), "grading:" + gradingId + ":backfill:" + queueScope,
                "productive-v1", grading.getSubmittedBy());
        return true;
    }

    @Transactional
    public void requestAiDraft(RequestAiDraftCommand command) {
        // ------------- [1]. Back office only, and only for a grading the caller is responsible for -------------
        Roles.requireBackOffice(currentUser);
        boolean admin = currentUser.hasRole(Roles.ADMIN);
        AnswerGrading grading = lockLatest(command.answerId());
        grading.requireRevision(command.expectedRevision());
        Optional<AnswerReviewAssignment> held = answerReviewAssignmentRepo
                .findByGradingIdAndEndedAtIsNull(grading.getId());
        UUID responsible = held.isPresent() ? held.get().getReviewerId() : grading.getPromptAuthorId();
        if (!admin && !command.requestedBy().equals(responsible)) {
            throw new ForbiddenException("This grading is not yours to mark");
        }
        // ------------- [2]. The grading waits for a person and has no draft yet; the AI must be on -------------
        grading.requireAiDraftable();
        if (!aiEnabled) {
            throw new ConflictException("AI_UNAVAILABLE", "The AI is not available");
        }
        // ------------- [3]. One job at a time, paid from the requester's own daily allowance -------------
        queue.lockBudget(command.requestedBy());
        if (queue.hasOpenJob("ANSWER_GRADING", grading.getId())) {
            throw new ConflictException("AI_DRAFT_IN_PROGRESS", "The AI is already drafting this grading");
        }
        if (!queue.hasDailyAllowance(command.requestedBy())) {
            throw new ConflictException("AI_DAILY_LIMIT_REACHED", "Today's AI allowance is used up");
        }
        queue.enqueueAnswerGrading(grading.getId(), payload(grading),
                "grading:" + grading.getId() + ":draft:" + clock.instant().toEpochMilli(), "productive-v1",
                command.requestedBy());
    }

    private AnswerGrading lockLatest(UUID answerId) {
        return answerGradingRepo.lockLatestByAnswerId(answerId)
                .orElseThrow(() -> new NotFoundException("The answer has no grading"));
    }

    private Grading grading(AnswerGrading grading) {
        return new Grading(grading.getAnswerId(), grading.getRevision(), grading.getStatus().name(),
                grading.getOverall(), grading.getReport(), grading.getTranscript(), grading.getGradedAt());
    }
}
