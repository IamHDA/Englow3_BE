package com.englow3.roadmap.dto.result;

import java.util.UUID;

/**
 * The attempt of the LEVEL_CHECK paper the client opens its sections on.
 *
 * @param resumed
 *            the learner already had this attempt open
 */
public record StartedLevelCheckResult(UUID examAttemptId, UUID examId, boolean resumed) {
}
