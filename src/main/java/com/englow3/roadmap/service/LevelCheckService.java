package com.englow3.roadmap.service;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.exam.api.FullAttemptStarter;
import com.englow3.exam.api.ScoredExamAttemptReader;
import com.englow3.exam.api.ScoredExamAttemptReader.Sitting;
import com.englow3.roadmap.dto.result.LevelCheckResult;
import com.englow3.roadmap.dto.result.StartedLevelCheckResult;
import com.englow3.roadmap.helper.LevelCheckReading;
import com.englow3.roadmap.query.ContentCatalogQuery;
import com.englow3.roadmap.query.LevelBandQuery;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.LearnerGoalReader;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

/**
 * The learner's level check: a full attempt of the published LEVEL_CHECK exam paper, sat through the exam endpoints
 * (Speaking may be skipped there). The roadmap keeps no record of its own; it reads the attempt, and the result is
 * recorded by {@link LevelCheckRecorder} when the attempt is scored.
 */
@Service
@RequiredArgsConstructor
public class LevelCheckService {

    private final ScoredExamAttemptReader sittings;
    private final FullAttemptStarter starter;
    private final ContentCatalogQuery catalog;
    private final LevelBandQuery bands;
    private final LearnerGoalReader goalReader;
    private final UserDirectory userDirectory;
    private final Clock clock;

    /** Starts an attempt of the published level-check paper, or returns the one the learner already has open. */
    @Transactional
    public StartedLevelCheckResult start() {
        UUID userId = userDirectory.requireCurrentUserId();
        // LEVEL_CHECK papers are not in the learner catalogue, so this is the only way in; a level check would set the
        // profile level of a certificate learner, who is measured by the placement test. Milestone level checks only
        // exist on level roadmaps, whose learners are not certificate learners.
        Optional<LearnerGoalReader.Goal> goal = goalReader.read(userId);
        if (goal.map(LearnerGoalReader.Goal::certificateLearner).orElse(false)) {
            throw new BadRequestException("LEVEL_CHECK_NOT_FOR_CERTIFICATE",
                    "Certificate learners take the placement test instead");
        }
        Optional<Sitting> latest = sittings.latestFull(userId, LevelCheckRecorder.LEVEL_CHECK_PAPER);
        if (latest.isPresent() && "AWAITING_GRADES".equals(latest.get().status())) {
            // Every section is in; a new attempt would only be a second one before the first has a result.
            return new StartedLevelCheckResult(latest.get().attemptId(), latest.get().examId(), true);
        }
        UUID examId = latest.filter(open -> "IN_PROGRESS".equals(open.status())).map(Sitting::examId)
                // A paper written for the purpose the learner put first, the general paper otherwise.
                .or(() -> catalog.levelCheckPaper(goal.map(LearnerGoalReader.Goal::primaryPurpose).orElse(null),
                        sittings.examIdsOfFullSittings(userId, LevelCheckRecorder.LEVEL_CHECK_PAPER)))
                .orElseThrow(
                        () -> new NotFoundException("LEVEL_CHECK_PAPER_NOT_FOUND", "No level test is published yet"));
        FullAttemptStarter.Started started = starter.start(examId);
        return new StartedLevelCheckResult(started.attemptId(), started.examId(), started.resumed());
    }

    /** The learner's latest level-check attempt as it stands; empty when they have never started one. */
    @Transactional(readOnly = true)
    public Optional<LevelCheckResult> latest() {
        UUID userId = userDirectory.requireCurrentUserId();
        return sittings.latestFull(userId, LevelCheckRecorder.LEVEL_CHECK_PAPER).map(this::view);
    }

    private LevelCheckResult view(Sitting sitting) {
        LevelCheckReading reading = LevelCheckReading.of(sitting.sections(), sitting.scored(),
                bands.asOf(sitting.scoredAt() == null ? clock.instant() : sitting.scoredAt()));
        return new LevelCheckResult(sitting.attemptId(), sitting.examId(), sitting.status(), reading.speakingSkipped(),
                reading.vocabularyLevel(), reading.listeningLevel(), reading.speakingLevel(),
                reading.provisionalLevel(), reading.resultLevel(), sitting.startedAt(), sitting.scoredAt());
    }
}
