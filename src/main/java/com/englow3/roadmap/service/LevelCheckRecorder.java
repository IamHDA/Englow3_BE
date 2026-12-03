package com.englow3.roadmap.service;

import java.util.UUID;

/**
 * Takes a learner's level check into account once its sitting is scored: the level goes on the learner's profile and,
 * when the current stage has a level-check milestone the sitting began after, onto the milestone. Safe to repeat for
 * the same sitting. Joins the caller's transaction.
 */
public interface LevelCheckRecorder {

    /** A sitting that is not a scored full sitting of a LEVEL_CHECK paper, or is not the learner's, is ignored. */
    void record(UUID userId, UUID examAttemptId);
}
