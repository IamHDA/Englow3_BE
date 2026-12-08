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

    @Transactional
    public StartedLevelCheckResult start() {
        // ------------- [1]. Certificate learners take the placement test instead -------------
        UUID userId = userDirectory.requireCurrentUserId();
        Optional<LearnerGoalReader.Goal> goal = goalReader.read(userId);
        if (goal.map(LearnerGoalReader.Goal::certificateLearner).orElse(false)) {
            throw new BadRequestException("LEVEL_CHECK_NOT_FOR_CERTIFICATE",
                    "Certificate learners take the placement test instead");
        }
        // ------------- [2]. A test waiting for marks is shown again -------------
        Optional<Sitting> latest = sittings.latestFull(userId, LevelCheckRecorder.LEVEL_CHECK_PAPER);
        if (latest.isPresent() && "AWAITING_GRADES".equals(latest.get().status())) {
            return new StartedLevelCheckResult(latest.get().attemptId(), latest.get().examId(), true);
        }
        // ------------- [3]. Resume an open test, or pick a paper for the learner's purpose, then start it
        // -------------
        UUID examId = latest.filter(open -> "IN_PROGRESS".equals(open.status())).map(Sitting::examId)
                .or(() -> catalog.levelCheckPaper(goal.map(LearnerGoalReader.Goal::primaryPurpose).orElse(null),
                        sittings.examIdsOfFullSittings(userId, LevelCheckRecorder.LEVEL_CHECK_PAPER)))
                .orElseThrow(
                        () -> new NotFoundException("LEVEL_CHECK_PAPER_NOT_FOUND", "No level test is published yet"));
        FullAttemptStarter.Started started = starter.start(examId);
        return new StartedLevelCheckResult(started.attemptId(), started.examId(), started.resumed());
    }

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
