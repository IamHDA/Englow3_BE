package com.englow3.ai.api;

import java.util.UUID;

public interface AiJobQueue {
    /** Held only for the surrounding short transaction, shared by every AI feature. */
    void lockBudget(UUID userId);

    Usage usage(UUID userId);

    record Usage(int limit, int used, java.time.Instant resetsAt) {
    }

    boolean hasFailedTutorReply(UUID messageId, int revision);

    boolean hasFailedTutorTranscription(UUID recordingId);

    void enqueueTutorTranscription(UUID recordingId, String payload, String idempotencyKey, UUID userId);

    /** Scrubs content and fences a running job while preserving daily usage accounting. */
    void purgeTutorRecording(UUID recordingId, UUID userId);

    void purgeTutorData(UUID userId);

    Operations operations();

    record Operations(long pending, long running, long completedToday, long failedToday,
            java.time.Instant oldestPendingAt, String scope, Metrics metrics) {
    }

    record Metrics(long samples, Double queueP95Ms, Double completionP95Ms, long knownInputTokens,
            long knownOutputTokens, long unknownUsageJobs, java.util.List<FailureCount> failures) {
    }

    record FailureCount(String code, long count) {
    }

    boolean hasFailedProductiveAssessment(UUID attemptId, int revision);

    void enqueueProductiveAssessment(UUID attemptId, String inputPayload, String idempotencyKey, String promptVersion,
            UUID requestedByUserId);

    boolean hasDailyAllowance(UUID userId);

    /**
     * How many more provider calls this learner may cause today: their ceiling minus what was counted since the start
     * of their day, never below zero, and zero while the platform's own ceiling is reached. {@link #hasDailyAllowance}
     * is whether this is above zero.
     */
    int remainingDailyAllowance(UUID userId);

    int dailyRequestLimit();

    /** The same ceiling for one learner - higher while a paid plan is in force. */
    int dailyRequestLimit(UUID userId);

    void enqueueSpeechAssessment(UUID attemptId, String inputPayload, String idempotencyKey, String promptVersion,
            UUID requestedByUserId);

    void enqueueTutorReply(UUID messageId, String inputPayload, String idempotencyKey, String promptVersion,
            UUID requestedByUserId);

    /**
     * Asks for a learning roadmap to be generated or adjusted. Outside the learner's daily allowance - the system asks
     * on their behalf - but bounded on its own, so a client stuck in a loop cannot spend the provider budget.
     */
    void enqueueRoadmapGeneration(UUID roadmapId, String inputPayload, String idempotencyKey, String promptVersion,
            UUID requestedByUserId);

    /**
     * Whether another roadmap generation would be accepted today. Lets the roadmap skip an automatic adjustment rather
     * than fail the request that noticed it was due.
     */
    boolean hasRoadmapAllowance(UUID userId);

    /**
     * Asks for one step of a content generation request. Outside the learners' daily allowance - staff ask, and the
     * generation module bounds how many requests a day each may make.
     */
    void enqueueContentGeneration(UUID requestId, String inputPayload, String idempotencyKey, UUID requestedByUserId);

    void enqueueTranslationAssessment(UUID attemptId, String inputPayload, String idempotencyKey, String promptVersion,
            UUID requestedByUserId);

    /**
     * Asks for an exam's Writing or Speaking answer to be marked. Counted against the learner's daily allowance like
     * any other call, but never refused here: the caller checks {@link #remainingDailyAllowance} under
     * {@link #lockBudget} and sends the answer to a person when it is spent, because a hand-in cannot be turned away.
     */
    void enqueueAnswerGrading(UUID gradingId, String inputPayload, String idempotencyKey, String promptVersion,
            UUID requestedByUserId);
}
