package com.englow3.ai.worker;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import com.englow3.ai.api.AiJobHandler;
import com.englow3.ai.client.AiServiceReadiness;
import com.englow3.ai.entity.AiJob;
import com.englow3.ai.entity.AiJobType;
import com.englow3.ai.service.AiJobWorkerQueue;
import com.englow3.ai.service.AiJobQueued;

import jakarta.annotation.PreDestroy;

/** Two reserved lanes. Claim only work that can start now; external I/O never holds a DB transaction. */
@Component
@ConditionalOnProperty(name = { "app.ai.enabled", "app.ai.worker.enabled" }, havingValue = "true")
public class AiJobWorker implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(AiJobWorker.class);
    /** A job that cannot start an attempt this long after it was queued is dropped: its learner has moved on. */
    private static final Duration EXPIRY = Duration.ofMinutes(15);
    private final AiJobWorkerQueue queue;
    private final Map<String, AiJobHandler> handlers;
    private final Duration lockTimeout;
    private final Duration maxRun;
    /** Content generation's own run limit: one step is a single long model call nobody is waiting on. */
    private final Duration generationMaxRun;
    /**
     * Content generation's own expiry. Four attempts that each run to the timeout take ~18 minutes, and its lane is
     * shared by every author's requests; nobody is waiting on the screen, so a late step is still worth running.
     */
    private final Duration generationExpiry;
    private final AiServiceReadiness readiness;
    /** One thread per lane: tutor, grading, and content generation. */
    private final ExecutorService executor = Executors.newFixedThreadPool(3);
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean tutorBusy = new AtomicBoolean();
    private final AtomicBoolean gradingBusy = new AtomicBoolean();
    private final AtomicBoolean generationBusy = new AtomicBoolean();
    private final AtomicBoolean wakeupQueued = new AtomicBoolean();
    private final Map<UUID, Running> running = new ConcurrentHashMap<>();
    private volatile boolean closing;

    private record Running(AiJob job, long started) {
    }

    public AiJobWorker(AiJobWorkerQueue queue, List<AiJobHandler> handlers, Duration lockTimeout, Duration maxRun) {
        this(queue, handlers, lockTimeout, maxRun, maxRun, EXPIRY, null);
    }

    @Autowired
    public AiJobWorker(AiJobWorkerQueue queue, List<AiJobHandler> handlers,
            @Value("${app.ai.worker.lock-timeout:3m}") Duration lockTimeout,
            @Value("${app.ai.worker.max-run:140s}") Duration maxRun,
            @Value("${app.ai.worker.generation-max-run:270s}") Duration generationMaxRun,
            @Value("${app.ai.worker.generation-expiry:30m}") Duration generationExpiry, AiServiceReadiness readiness) {
        this.queue = queue;
        this.handlers = handlers.stream().collect(Collectors.toUnmodifiableMap(AiJobHandler::handles, h -> h));
        this.lockTimeout = lockTimeout;
        this.maxRun = maxRun;
        this.generationMaxRun = generationMaxRun;
        this.generationExpiry = generationExpiry;
        this.readiness = readiness;
        heartbeat.scheduleWithFixedDelay(this::renew, 10, 10, TimeUnit.SECONDS);
    }

    @Scheduled(fixedDelayString = "${app.ai.worker.fixed-delay:2s}")
    public void drain() {
        dispatch(tutorBusy, List.of("TUTOR_REPLY", "TUTOR_TRANSCRIPTION"));
        dispatch(gradingBusy, List.of("PRODUCTIVE_ASSESSMENT", "ANSWER_GRADING", "SPEECH_ASSESSMENT",
                "ROADMAP_GENERATION", "TRANSLATION_ASSESSMENT"));
        // Its own lane: a generation step can take a couple of minutes and must not hold up a learner's grade.
        dispatch(generationBusy, List.of("CONTENT_GENERATION"));
    }

    /** No database or provider I/O on the submitting request's after-commit callback. */
    @TransactionalEventListener
    public void queued(AiJobQueued event) {
        wake();
    }

    private void wake() {
        if (closing || !wakeupQueued.compareAndSet(false, true))
            return;
        try {
            executor.execute(() -> {
                wakeupQueued.set(false);
                drain();
            });
        } catch (RejectedExecutionException stopping) {
            // A committed job stays durable for the next worker even during graceful shutdown.
            wakeupQueued.set(false);
        }
    }

    private void dispatch(AtomicBoolean busy, List<String> types) {
        if (closing || !busy.compareAndSet(false, true))
            return;
        AiJob claimed = null;
        try {
            List<AiJob> jobs = queue.claimBatch(1, types, lockTimeout);
            if (jobs.isEmpty()) {
                busy.set(false);
                return;
            }
            claimed = jobs.getFirst();
            AiJob job = claimed;
            running.put(job.getId(), new Running(job, System.nanoTime()));
            executor.execute(() -> {
                try {
                    execute(job);
                } finally {
                    running.remove(job.getId());
                    busy.set(false);
                    wake();
                }
            });
        } catch (RuntimeException failure) {
            busy.set(false);
            if (claimed != null) {
                running.remove(claimed.getId());
                queue.record(claimed.getId(), claimed.getStartedAt(),
                        AiJobHandler.Outcome.transientFailure("AI_WORKER_STOPPING", "Worker could not start"));
            }
            log.error("AI dispatch failed for lane {} exceptionType={}", types, failure.getClass().getSimpleName());
        }
    }

    private void execute(AiJob job) {
        long start = System.nanoTime();
        AiJobHandler handler = handlers.get(job.getJobType().name());
        AiJobHandler.Outcome outcome;
        try {
            if (job.getCreatedAt() != null
                    && Duration.between(job.getCreatedAt(), java.time.Instant.now()).compareTo(expiryOf(job)) > 0) {
                outcome = AiJobHandler.Outcome.permanentFailure("AI_JOB_EXPIRED",
                        "Processing could not start within its time budget");
            } else if (readiness != null && !readiness.isLive()) {
                queue.defer(job.getId(), job.getStartedAt(), Duration.ofSeconds(10));
                return;
            } else
                outcome = handler == null
                        ? AiJobHandler.Outcome.permanentFailure("AI_JOB_NO_HANDLER", "No handler registered")
                        : handler.run(job.getId(), job.getTargetId(), job.getInputPayload());
            if (Duration.ofNanos(System.nanoTime() - start).compareTo(maxRunOf(job)) > 0) {
                outcome = AiJobHandler.Outcome.transientFailure("AI_JOB_DEADLINE",
                        "Processing exceeded its time budget");
            }
        } catch (RuntimeException failure) {
            // Provider/parser exceptions can contain learner text or response bodies.
            log.error("AI computation failed id={} exceptionType={}", job.getId(), failure.getClass().getSimpleName());
            outcome = AiJobHandler.Outcome.transientFailure("AI_JOB_HANDLER_ERROR", "Processing failed");
        }
        AiJobHandler.Outcome result = outcome;
        try {
            if (queue.record(job.getId(), job.getStartedAt(), result, () -> {
                if (handler != null)
                    handler.complete(job.getTargetId(), job.getInputPayload(), result.outputPayload());
            }))
                gaveUp(job, result.errorCode());
        } catch (RuntimeException failure) {
            // A completion transaction rolled back. Its durable job remains recoverable.
            log.error("AI completion failed id={} exceptionType={}", job.getId(), failure.getClass().getSimpleName());
        } finally {
            log.info("AI attempt finished id={} type={} durationMs={} success={}", job.getId(), job.getJobType(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), result.success());
        }
    }

    private void renew() {
        running.values().forEach(active -> {
            if (Duration.ofNanos(System.nanoTime() - active.started()).compareTo(maxRunOf(active.job())) >= 0)
                return;
            try {
                queue.heartbeat(active.job().getId(), active.job().getStartedAt(), lockTimeout);
            } catch (RuntimeException failure) {
                log.warn("AI heartbeat failed id={}", active.job().getId());
            }
        });
    }

    private Duration maxRunOf(AiJob job) {
        return job.getJobType() == AiJobType.CONTENT_GENERATION ? generationMaxRun : maxRun;
    }

    private Duration expiryOf(AiJob job) {
        return job.getJobType() == AiJobType.CONTENT_GENERATION ? generationExpiry : EXPIRY;
    }

    @Scheduled(fixedDelayString = "${app.ai.worker.reconcile-delay:30s}")
    public void reclaimStalled() {
        queue.reclaimStalled(lockTimeout).stream().filter(AiJob::finished)
                .forEach(job -> gaveUp(job, "AI_JOB_STALLED"));
    }

    private void gaveUp(AiJob job, String code) {
        AiJobHandler handler = handlers.get(job.getJobType().name());
        if (handler == null)
            return;
        try {
            handler.onGaveUp(job.getTargetId(), job.getInputPayload(), code);
        } catch (RuntimeException failure) {
            log.error("AI terminal notification failed id={} exceptionType={}", job.getId(),
                    failure.getClass().getSimpleName());
        }
    }

    @PreDestroy
    public void close() {
        closing = true;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(8, TimeUnit.SECONDS))
                executor.shutdownNow();
        } catch (InterruptedException interrupted) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        } finally {
            heartbeat.shutdownNow();
        }
    }
}
