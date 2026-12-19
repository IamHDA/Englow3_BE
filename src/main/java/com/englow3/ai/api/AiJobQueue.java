package com.englow3.ai.api;

import java.util.UUID;
import java.time.Instant;
import java.util.List;

public interface AiJobQueue {
    void lockBudget(UUID userId);

    Usage usage(UUID userId);

    record Usage(int limit, int used, Instant resetsAt) {
    }

    boolean hasFailedTutorReply(UUID messageId, int revision);

    boolean hasFailedTutorTranscription(UUID recordingId);

    void enqueueTutorTranscription(UUID recordingId, String payload, String idempotencyKey, UUID userId);

    void purgeTutorRecording(UUID recordingId, UUID userId);

    void purgeTutorData(UUID userId);

    void purgeTutorReplies(List<UUID> messageIds, UUID userId);

    Operations operations();

    record Operations(long pending, long running, long completedToday, long failedToday, Instant oldestPendingAt,
            String scope, Metrics metrics) {
    }

    record Metrics(long samples, Double queueP95Ms, Double completionP95Ms, long knownInputTokens,
            long knownOutputTokens, long unknownUsageJobs, List<FailureCount> failures) {
    }

    record FailureCount(String code, long count) {
    }

    boolean hasDailyAllowance(UUID userId);

    /** Whether a job for this target is still waiting or running. */
    boolean hasOpenJob(String targetType, UUID targetId);

    int remainingDailyAllowance(UUID userId);

    int dailyRequestLimit();

    void enqueueTutorReply(UUID messageId, String inputPayload, String idempotencyKey, String promptVersion,
            UUID requestedByUserId);

    void enqueueRoadmapGeneration(UUID roadmapId, String inputPayload, String idempotencyKey, String promptVersion,
            UUID requestedByUserId);

    boolean hasRoadmapAllowance(UUID userId);

    void enqueueAnswerGrading(UUID gradingId, String inputPayload, String idempotencyKey, String promptVersion,
            UUID requestedByUserId);
}
