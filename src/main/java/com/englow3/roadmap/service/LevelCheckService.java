package com.englow3.roadmap.service;

import java.util.Optional;

import com.englow3.roadmap.dto.result.LevelCheckResult;
import com.englow3.roadmap.dto.result.StartedLevelCheckResult;

/**
 * The learner's level check: a full attempt of the published LEVEL_CHECK exam paper, sat through the exam endpoints
 * (Speaking may be skipped there). The roadmap keeps no record of its own; it reads the attempt, and the result is
 * recorded by {@link LevelCheckRecorder} when the attempt is scored.
 */
public interface LevelCheckService {

    /** Starts an attempt of the published level-check paper, or returns the one the learner already has open. */
    StartedLevelCheckResult start();

    /** The learner's latest level-check attempt as it stands; empty when they have never started one. */
    Optional<LevelCheckResult> latest();
}
