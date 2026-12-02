package com.englow3.exam.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A learner's sitting as section scores, for the learning roadmap: its milestones and its level check both need to know
 * how a sitting went without reading the exam module's tables.
 */
public interface ScoredExamAttemptReader {

    /** Empty when the attempt does not exist or belongs to someone else. */
    Optional<Sitting> read(UUID attemptId, UUID ownerId);

    /**
     * The learner's most recent scored full sitting of {@code examId} started at or after {@code since} - how the
     * roadmap finds the sitting a learner made of a level-check paper without the exam screens having to report it.
     */
    Optional<Sitting> latestFullSitting(UUID examId, UUID ownerId, Instant since);

    /**
     * The learner's most recent full sitting of a paper of this type, in whatever state - how the roadmap shows the
     * level check without keeping a row of its own. Sections show what is marked so far.
     */
    Optional<Sitting> latestFull(UUID ownerId, String examType);

    /** The papers of this type the learner has sat in full, so a retake can be given a fresh one. */
    List<UUID> examIdsOfFullSittings(UUID ownerId, String examType);

    /**
     * A page of full sittings of papers of this type scored since {@code since}, oldest first - the roadmap's sweep for
     * results whose announcement was lost.
     */
    List<SittingRef> scoredFullSince(String examType, Instant since, int page, int size);

    record SittingRef(UUID attemptId, UUID ownerId) {
    }

    /**
     * @param examType
     *            PLACEMENT, MOCK or LEVEL_CHECK
     * @param scored
     *            false while the sitting is still open; scores are then null and sections show what is marked so far
     * @param status
     *            IN_PROGRESS, AWAITING_GRADES, SCORED or EXPIRED
     * @param full
     *            a full sitting rather than a practice of chosen parts
     * @param convertedScore
     *            the certificate-scale score (band, TOEIC points) where the paper has a conversion; otherwise null
     */
    record Sitting(UUID attemptId, UUID examId, String examType, String certificateType, String certificateVariant,
            boolean scored, boolean full, BigDecimal scorePercentage, BigDecimal convertedScore, Instant scoredAt,
            List<SectionScore> sections, Instant startedAt, String status) {
    }

    /**
     * Points awarded in one section against the points it was worth; unanswered questions count as zero.
     *
     * @param awarded
     *            null while the section has no marks: not handed in, skipped, or waiting on Writing/Speaking marks
     * @param status
     *            NOT_STARTED, IN_PROGRESS, SUBMITTED, EXPIRED or SKIPPED
     */
    record SectionScore(String sectionType, BigDecimal awarded, BigDecimal max, String status) {
    }
}
