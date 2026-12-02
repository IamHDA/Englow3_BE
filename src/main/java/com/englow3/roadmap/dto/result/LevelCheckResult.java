package com.englow3.roadmap.dto.result;

import java.time.Instant;
import java.util.UUID;

import com.englow3.roadmap.entity.CefrLevel;

/**
 * The learner's latest level check: a sitting of the LEVEL_CHECK paper and what it shows so far.
 *
 * @param status
 *            the attempt's own: IN_PROGRESS, AWAITING_GRADES (Speaking has no marks yet), SCORED or EXPIRED
 * @param speakingSkipped
 *            the learner left the Speaking section out
 * @param vocabLevel
 *            the vocabulary and grammar (READING) section's band; null until it has marks, likewise the next two
 * @param provisionalLevel
 *            the written parts alone while there is no final level; null otherwise
 * @param resultLevel
 *            the combined band; null until the attempt is scored
 * @param scoredAt
 *            null until scored
 */
public record LevelCheckResult(UUID examAttemptId, UUID examId, String status, boolean speakingSkipped,
        CefrLevel vocabLevel, CefrLevel listeningLevel, CefrLevel speakingLevel, CefrLevel provisionalLevel,
        CefrLevel resultLevel, Instant startedAt, Instant scoredAt) {
}
