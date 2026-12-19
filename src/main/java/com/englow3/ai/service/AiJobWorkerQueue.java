package com.englow3.ai.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.ai.api.AiJobHandler;
import com.englow3.ai.api.AiJobQueue;
import com.englow3.ai.entity.AiJob;
import com.englow3.ai.entity.AiJobStatus;
import com.englow3.ai.entity.AiJobType;
import com.englow3.ai.repository.AiJobRepository;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.time.StudyCalendar;

import lombok.RequiredArgsConstructor;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;

@Service
@RequiredArgsConstructor
public class AiJobWorkerQueue implements AiJobQueue {

    private static final Logger log = LoggerFactory.getLogger(AiJobQueue.class);

    private final AiJobRepository jobRepo;
    private final StudyCalendar calendar;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    @Value("${app.ai.queue-scope}")
    private String queueScope = "testing";
    @Value("${app.ai.max-outstanding-jobs}")
    private int maxOutstandingJobs = 200;

    @Override
    @Transactional(readOnly = true)
    public Operations operations() {
        // ------------- [1]. Today's latency, token and failure metrics -------------
        var stats = jobRepo.queueStats(queueScope, calendar.startOfToday());
        Metrics metrics = stats == null ? null
                : new Metrics(stats.getSamples(), stats.getQueueP95Ms(), stats.getCompletionP95Ms(),
                        stats.getKnownInputTokens(), stats.getKnownOutputTokens(), stats.getUnknownUsageJobs(),
                        jobRepo.terminalFailures(queueScope, calendar.startOfToday()).stream()
                                .map(f -> new FailureCount(f.getCode(), f.getCount())).toList());
        // ------------- [2]. Queue counts and the oldest pending job -------------
        return new Operations(jobRepo.countByQueueScopeAndStatus(queueScope, AiJobStatus.PENDING),
                jobRepo.countByQueueScopeAndStatus(queueScope, AiJobStatus.RUNNING),
                jobRepo.countByQueueScopeAndStatusAndCompletedAtGreaterThanEqual(queueScope, AiJobStatus.SUCCEEDED,
                        calendar.startOfToday()),
                jobRepo.countByQueueScopeAndStatusAndCompletedAtGreaterThanEqual(queueScope, AiJobStatus.FAILED,
                        calendar.startOfToday()),
                jobRepo.findFirstByQueueScopeAndStatusOrderByCreatedAtAsc(queueScope, AiJobStatus.PENDING)
                        .map(AiJob::getCreatedAt).orElse(null),
                queueScope, metrics);
    }

    @Override
    @Transactional
    public void lockBudget(UUID userId) {
        jobRepo.lockProductiveBudget(userId.toString());
    }

    @Override
    @Transactional(readOnly = true)
    public Usage usage(UUID userId) {
        long used = jobRepo.countRequestedSince(userId, calendar.startOfToday());
        return new Usage(dailyRequestLimit, (int) Math.min(Integer.MAX_VALUE, used),
                calendar.today().plusDays(1).atStartOfDay(calendar.zone()).toInstant());
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasFailedTutorReply(UUID messageId, int revision) {
        String key = "TUTOR_MESSAGE:" + messageId + (revision == 0 ? "" : ":" + revision);
        return jobRepo.findByIdempotencyKey(key).filter(job -> queueScope.equals(job.getQueueScope()))
                .map(job -> job.getStatus() == AiJobStatus.FAILED).orElse(false);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasFailedTutorTranscription(UUID recordingId) {
        return jobRepo.findByIdempotencyKey("TUTOR_AUDIO:" + recordingId)
                .filter(job -> queueScope.equals(job.getQueueScope())).map(job -> job.getStatus() == AiJobStatus.FAILED)
                .orElse(false);
    }

    @Override
    @Transactional
    public void enqueueTutorTranscription(UUID recordingId, String payload, String idempotencyKey, UUID userId) {
        lockBudget(userId);
        if (jobRepo.findByIdempotencyKey(idempotencyKey).isEmpty()) {
            if (!hasDailyAllowance(userId))
                throw new ConflictException("TUTOR_DAILY_LIMIT_REACHED",
                        "Today's shared AI allowance has been reached");
            if (jobRepo.countRequestedSince(userId, clock.instant().minusSeconds(60)) >= 10)
                throw new ConflictException("TUTOR_RATE_LIMIT", "Please wait a minute before trying again");
        }
        enqueue(AiJobType.TUTOR_TRANSCRIPTION, "TUTOR_RECORDING", recordingId, payload, idempotencyKey,
                "tutor-transcription-v1", userId);
    }

    @Override
    @Transactional
    public void purgeTutorRecording(UUID recordingId, UUID userId) {
        jobRepo.lockOwnedTarget("TUTOR_RECORDING", recordingId, userId)
                .forEach(job -> job.purgeContent(clock.instant()));
    }

    @Override
    @Transactional
    public void purgeTutorData(UUID userId) {
        lockBudget(userId);
        jobRepo.lockTutorDataForUser(userId).forEach(job -> job.purgeContent(clock.instant()));
    }

    @Override
    @Transactional
    public void purgeTutorReplies(List<UUID> messageIds, UUID userId) {
        if (messageIds.isEmpty())
            return;
        jobRepo.lockOwnedTargets("TUTOR_MESSAGE", messageIds, userId).forEach(job -> job.purgeContent(clock.instant()));
    }

    @Value("${app.ai.provider}")
    private String providerName;

    @Value("${app.ai.default-model}")
    private String defaultModel;

    @Value("${app.ai.daily-request-limit}")
    private int dailyRequestLimit;

    @Value("${app.ai.platform-daily-request-limit}")
    private int platformDailyRequestLimit;

    private static final short MAX_RETRY_COUNT = 3;

    @Override
    @Transactional(readOnly = true)
    public boolean hasOpenJob(String targetType, UUID targetId) {
        return jobRepo.findByTargetTypeAndTargetIdOrderByCreatedAtDesc(targetType, targetId).stream()
                .anyMatch(job -> job.getStatus() == AiJobStatus.PENDING || job.getStatus() == AiJobStatus.RUNNING);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasDailyAllowance(UUID userId) {
        return remainingDailyAllowance(userId) > 0;
    }

    @Override
    @Transactional(readOnly = true)
    public int remainingDailyAllowance(UUID userId) {
        if (platformCeilingReached()) {
            return 0;
        }
        long used = jobRepo.countRequestedSince(userId, calendar.startOfToday());
        return (int) Math.max(0, dailyRequestLimit - used);
    }

    private boolean platformCeilingReached() {
        if (platformDailyRequestLimit <= 0) {
            return false;
        }
        long spent = jobRepo.countByQueueScopeAndCreatedAtGreaterThanEqual(queueScope, calendar.startOfToday());
        if (spent >= platformDailyRequestLimit) {
            log.warn("Platform AI ceiling reached for scope {}: {} of {} requests today", queueScope, spent,
                    platformDailyRequestLimit);
            return true;
        }
        return false;
    }

    public int dailyRequestLimit() {
        return dailyRequestLimit;
    }

    private AiJob enqueue(AiJobType jobType, String targetType, UUID targetId, String inputPayload,
            String idempotencyKey, String promptVersion, UUID requestedByUserId) {
        // ------------- [1]. The same idempotency key reuses the existing job -------------
        return jobRepo.findByIdempotencyKey(idempotencyKey).orElseGet(() -> {
            // ------------- [2]. Refuse when too many jobs are outstanding -------------
            jobRepo.lockProductiveBudget("queue:" + queueScope);
            long outstanding = jobRepo.countByQueueScopeAndStatus(queueScope, AiJobStatus.PENDING)
                    + jobRepo.countByQueueScopeAndStatus(queueScope, AiJobStatus.RUNNING);
            if (outstanding >= maxOutstandingJobs)
                throw new ConflictException("AI_QUEUE_BUSY", "The AI queue is busy; please try again shortly");
            // ------------- [3]. Create the job in this queue -------------
            AiJob job = AiJob.pending(jobType, targetType, targetId, providerName, defaultModel, promptVersion,
                    inputPayload, idempotencyKey, MAX_RETRY_COUNT, requestedByUserId);
            job.scopeTo(queueScope);
            try {
                // ------------- [4]. Save it, or return the job a concurrent request saved -------------
                var saved = jobRepo.saveAndFlush(job);
                events.publishEvent(new AiJobQueued());
                return saved;
            } catch (DataIntegrityViolationException raced) {
                return jobRepo.findByIdempotencyKey(idempotencyKey).orElseThrow(() -> raced);
            }
        });
    }

    static final int ROADMAP_DAILY_LIMIT = 5;

    @Override
    @Transactional(readOnly = true)
    public boolean hasRoadmapAllowance(UUID userId) {
        return jobRepo.countRoadmapGenerationsSince(userId, calendar.startOfToday()) < ROADMAP_DAILY_LIMIT;
    }

    @Override
    @Transactional
    public void enqueueRoadmapGeneration(UUID roadmapId, String inputPayload, String idempotencyKey,
            String promptVersion, UUID requestedByUserId) {
        lockBudget(requestedByUserId);
        if (jobRepo.findByIdempotencyKey(idempotencyKey).isEmpty() && jobRepo
                .countRoadmapGenerationsSince(requestedByUserId, calendar.startOfToday()) >= ROADMAP_DAILY_LIMIT) {
            throw new ConflictException("ROADMAP_DAILY_LIMIT", "The roadmap has been rebuilt too often today");
        }
        enqueue(AiJobType.ROADMAP_GENERATION, "LEARNING_ROADMAP", roadmapId, inputPayload, idempotencyKey,
                promptVersion, requestedByUserId);
    }

    @Override
    @Transactional
    public void enqueueTutorReply(UUID messageId, String inputPayload, String idempotencyKey, String promptVersion,
            UUID requestedByUserId) {
        lockBudget(requestedByUserId);
        if (jobRepo.findByIdempotencyKey(idempotencyKey).isEmpty()) {
            if (!hasDailyAllowance(requestedByUserId)) {
                throw new ConflictException("TUTOR_DAILY_LIMIT_REACHED", "Today's AI allowance has been reached");
            }
            if (jobRepo.countRequestedSince(requestedByUserId, clock.instant().minusSeconds(60)) >= 10) {
                throw new ConflictException("TUTOR_RATE_LIMIT", "Please wait a minute before asking again");
            }
        }
        enqueue(AiJobType.TUTOR_REPLY, "TUTOR_MESSAGE", messageId, inputPayload, idempotencyKey, promptVersion,
                requestedByUserId);
    }

    @Override
    @Transactional
    public void enqueueAnswerGrading(UUID gradingId, String inputPayload, String idempotencyKey, String promptVersion,
            UUID requestedByUserId) {
        enqueue(AiJobType.ANSWER_GRADING, "ANSWER_GRADING", gradingId, inputPayload, idempotencyKey, promptVersion,
                requestedByUserId);
    }

    @Transactional
    public List<AiJob> claimBatch(int limit) {
        return claimBatch(limit, Arrays.stream(AiJobType.values()).map(Enum::name).toList(), Duration.ofMinutes(3));
    }

    @Transactional
    public List<AiJob> claimBatch(int limit, List<String> types, Duration lease) {
        if (limit < 1 || types.isEmpty())
            return List.of();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<AiJob> claimed = jobRepo.lockNextByTypes(now, limit, types, queueScope);
        claimed.forEach(job -> {
            job.claim(now);
            job.renewLease(now.plus(lease));
            log.info("AI job claimed id={} type={} queueMs={}", job.getId(), job.getJobType(),
                    job.getCreatedAt() == null ? 0 : Duration.between(job.getCreatedAt(), now).toMillis());
        });
        return claimed;
    }

    @Transactional
    public boolean heartbeat(UUID jobId, Instant claimedAt, Duration lease) {
        return jobRepo.heartbeat(jobId, claimedAt, clock.instant().plus(lease)) == 1;
    }

    @Transactional
    public void defer(UUID jobId, Instant claimedAt, Duration delay) {
        jobRepo.lockById(jobId)
                .filter(job -> job.getStatus() == AiJobStatus.RUNNING && sameInstant(job.getStartedAt(), claimedAt))
                .ifPresent(job -> job.releaseUntil(clock.instant().plus(delay)));
    }

    @Transactional
    public boolean recordAndCheckGaveUp(UUID jobId, AiJobHandler.Outcome outcome) {
        return recordAndCheckGaveUp(jobId, null, outcome);
    }

    @Transactional
    public boolean recordAndCheckGaveUp(UUID jobId, Instant claimedAt, AiJobHandler.Outcome outcome) {
        return recordAndCheckGaveUp(jobId, claimedAt, outcome, () -> {
        });
    }

    @Transactional
    public boolean recordAndCheckGaveUp(UUID jobId, Instant claimedAt, AiJobHandler.Outcome outcome,
            Runnable onSuccess) {
        // ------------- [1]. Lock the job -------------
        Instant now = clock.instant();
        return jobRepo.lockById(jobId).map(job -> {
            // ------------- [2]. Drop an outcome that arrives after the claim was lost -------------
            if (job.getStatus() != AiJobStatus.RUNNING
                    || (claimedAt != null && !sameInstant(job.getStartedAt(), claimedAt))) {
                log.warn("Dropped a late outcome for AI job {}: it is {} and no longer under that claim", jobId,
                        job.getStatus());
                return false;
            }
            if (outcome.success()) {
                // ------------- [3]. Success: apply the result, then mark the job done -------------
                onSuccess.run();
                job.succeed(outcome.outputPayload(), now);
            } else {
                // ------------- [4]. Failure: record it and schedule any retry -------------
                job.fail(outcome.errorCode(), outcome.errorMessage(), outcome.retryable(), now);
                if (outcome.retryable())
                    job.deferRetry(now.plus(RetryBackoff.delayAfter(job.getRetryCount() - 1))
                            .plusMillis(ThreadLocalRandom.current().nextLong(1000)));
                if (outcome.retryAfter() != null)
                    job.deferRetry(now.plus(outcome.retryAfter()));
                if (outcome.retryable())
                    job.deferRetry(now.plus(RetryBackoff.floorFor(outcome.errorCode())));
            }
            return job.getStatus() == AiJobStatus.FAILED;
        }).orElse(false);
    }

    @Transactional
    public List<AiJob> reclaimStalled(Duration lockTimeout) {
        Instant now = clock.instant();
        List<AiJob> stalled = jobRepo.lockStalled(now, now.minus(lockTimeout), queueScope);
        stalled.forEach(job -> job.reclaim(now));

        return stalled;
    }

    @Transactional(readOnly = true)
    public List<AiJob> jobsFor(String targetType, UUID targetId) {
        return jobRepo.findByTargetTypeAndTargetIdOrderByCreatedAtDesc(targetType, targetId);
    }

    private static boolean sameInstant(Instant stored, Instant claimed) {
        return stored != null && Duration.between(stored, claimed).abs().compareTo(ONE_MICROSECOND) <= 0;
    }

    private static final Duration ONE_MICROSECOND = Duration.ofNanos(1_000);
}
