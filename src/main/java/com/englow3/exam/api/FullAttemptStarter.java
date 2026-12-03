package com.englow3.exam.api;

import java.util.UUID;

/**
 * Starts the signed-in learner's full attempt of a paper on behalf of another module's flow, as the exam screens do.
 */
public interface FullAttemptStarter {

    /**
     * Opens a full attempt of a published paper, or returns the one the learner already has open.
     *
     * @param resumed
     *            the attempt was already open
     */
    record Started(UUID attemptId, UUID examId, boolean resumed) {
    }

    Started start(UUID examId);
}
