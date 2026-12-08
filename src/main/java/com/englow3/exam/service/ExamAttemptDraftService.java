package com.englow3.exam.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.exam.dto.command.SaveExamDraftCommand;
import com.englow3.exam.dto.result.ExamDraftResult;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamAttemptDraft;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.helper.AttemptOwnership;
import com.englow3.exam.helper.SubmissionGrader;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.repository.ExamAttemptDraftRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.shared.error.ConflictException;
import com.englow3.user.api.UserDirectory;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** The saved answers of a whole (unsectioned) attempt, and the heartbeat that keeps it from being abandoned. */
@Service
public class ExamAttemptDraftService {

    private final ExamAttemptRepository attemptRepo;
    private final ExamAttemptDraftRepository draftRepo;
    private final ExamGradingQuery gradingQuery;
    private final UserDirectory userDirectory;
    private final ExamAttemptScoringService scoring;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Duration fullAttemptGrace;

    public ExamAttemptDraftService(ExamAttemptRepository attemptRepo, ExamAttemptDraftRepository draftRepo,
            ExamGradingQuery gradingQuery, UserDirectory userDirectory, ExamAttemptScoringService scoring,
            ObjectMapper mapper, Clock clock, @Value("${app.exam.full-attempt-grace:PT2M}") Duration fullAttemptGrace) {
        this.attemptRepo = attemptRepo;
        this.draftRepo = draftRepo;
        this.gradingQuery = gradingQuery;
        this.userDirectory = userDirectory;
        this.scoring = scoring;
        this.mapper = mapper;
        this.clock = clock;
        this.fullAttemptGrace = fullAttemptGrace;
    }

    @Transactional(readOnly = true)
    public ExamDraftResult draft(UUID id) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findById(id), id);
        var saved = draftRepo.findById(id);
        return new ExamDraftResult(scoring.storedAnswers(id), saved.map(d -> d.getRevision()).orElse(0L),
                saved.map(d -> d.getSavedAt()).orElse(attempt.getStartedAt()));
    }

    @Transactional
    public ExamDraftResult saveDraft(SaveExamDraftCommand c) {
        // ------------- [1]. Lock the attempt; only an unsectioned, open, recent one saves here -------------
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(c.attemptId()), c.attemptId());
        if (attempt.isSectioned()) {
            throw new ConflictException("DRAFT_SAVED_PER_SECTION",
                    "Answers of this attempt are saved one section at a time");
        }
        Instant now = clock.instant();
        if (attempt.getStatus() != ExamAttemptStatus.IN_PROGRESS || !now.isBefore(attempt.getExpiresAt())) {
            throw new ConflictException("ATTEMPT_EXPIRED", "Answers can only be saved before the deadline");
        }
        attempt.requireNotAbandoned(now, fullAttemptGrace);
        // ------------- [2]. Validate the answers -------------
        Map<UUID, GradingQuestion> questions = gradingQuery.load(attempt).stream()
                .collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        SubmissionGrader.validate(c.answers(), questions);
        // ------------- [3]. Replace the draft at the version the client had -------------
        var draft = draftRepo.findById(c.attemptId()).orElseGet(() -> ExamAttemptDraft.empty(c.attemptId(), now));
        try {
            draft.replace(c.version(), mapper.writeValueAsString(c.answers()), now);
        } catch (JacksonException failure) {
            throw new IllegalStateException("Cannot serialize exam draft");
        }
        draftRepo.saveAndFlush(draft);
        attempt.touch(now);
        return new ExamDraftResult(c.answers(), draft.getRevision(), draft.getSavedAt());
    }

    @Transactional
    public boolean heartbeat(UUID attemptId) {
        ExamAttempt attempt = requireOwnedAttempt(attemptRepo.findByIdForUpdate(attemptId), attemptId);
        Instant now = clock.instant();
        if (attempt.getStatus() != ExamAttemptStatus.IN_PROGRESS || !now.isBefore(attempt.getExpiresAt())) {
            return false;
        }
        if (attempt.isAbandoned(now, fullAttemptGrace)) {
            scoring.finalizeAbandonedLocked(attemptId, now);
            return false;
        }
        attempt.touch(now);
        return true;
    }

    private ExamAttempt requireOwnedAttempt(Optional<ExamAttempt> candidate, UUID attemptId) {
        return AttemptOwnership.requireOwned(candidate, userDirectory.requireCurrentUserId(), attemptId);
    }
}
