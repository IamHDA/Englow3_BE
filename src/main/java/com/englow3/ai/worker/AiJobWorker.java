package com.englow3.ai.worker;

import java.time.Clock;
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
import com.englow3.ai.service.AiJobWorkerQueue;
import com.englow3.ai.service.AiJobQueued;

import jakarta.annotation.PreDestroy;

@Component
@ConditionalOnProperty(name = { "app.ai.enabled", "app.ai.worker.enabled" }, havingValue = "true")
public class AiJobWorker implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(AiJobWorker.class);
    private static final Duration EXPIRY = Duration.ofMinutes(15);
    private final AiJobWorkerQueue queue;
    private final Map<String, AiJobHandler> handlers;
    private final Duration lockTimeout;
    private final Duration maxRun;
    private final AiServiceReadiness readiness;
    private final Clock clock;
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean tutorBusy = new AtomicBoolean();
    private final AtomicBoolean gradingBusy = new AtomicBoolean();
    private final AtomicBoolean wakeupQueued = new AtomicBoolean();
    private final Map<UUID, Running> running = new ConcurrentHashMap<>();
    private volatile boolean closing;

    private record Running(AiJob job, long started) {
    }

    public AiJobWorker(AiJobWorkerQueue queue, List<AiJobHandler> handlers, Duration lockTimeout, Duration maxRun) {
        this(queue, handlers, lockTimeout, maxRun, null, Clock.systemUTC());
    }

    @Autowired
    public AiJobWorker(AiJobWorkerQueue queue, List<AiJobHandler> handlers,
            @Value("${app.ai.worker.lock-timeout}") Duration lockTimeout,
            @Value("${app.ai.worker.max-run}") Duration maxRun, AiServiceReadiness readiness, Clock clock) {
        this.queue = queue;
        this.handlers = handlers.stream().collect(Collectors.toUnmodifiableMap(AiJobHandler::jobType, h -> h));
        this.lockTimeout = lockTimeout;
        this.maxRun = maxRun;
        this.readiness = readiness;
        this.clock = clock;
        heartbeat.scheduleWithFixedDelay(this::renew, 10, 10, TimeUnit.SECONDS);
    }

    @Scheduled(fixedDelayString = "${app.ai.worker.fixed-delay:2s}")
    public void drain() {
        dispatch(tutorBusy, List.of("TUTOR_REPLY", "TUTOR_TRANSCRIPTION"));
        dispatch(gradingBusy, List.of("ROADMAP_GENERATION", "ANSWER_GRADING"));
    }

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
            wakeupQueued.set(false);
        }
    }

    private void dispatch(AtomicBoolean busy, List<String> types) {
        // ------------- [1]. One job per lane at a time -------------
        if (closing || !busy.compareAndSet(false, true))
            return;
        AiJob claimed = null;
        try {
            // ------------- [2]. Claim the next job -------------
            List<AiJob> jobs = queue.claimBatch(1, types, lockTimeout);
            if (jobs.isEmpty()) {
                busy.set(false);
                return;
            }
            // ------------- [3]. Run it on the executor and free the lane afterwards -------------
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
            // ------------- [4]. Could not start: release the lane and hand the job back -------------
            busy.set(false);
            if (claimed != null) {
                running.remove(claimed.getId());
                queue.recordAndCheckGaveUp(claimed.getId(), claimed.getStartedAt(),
                        AiJobHandler.Outcome.transientFailure("AI_WORKER_STOPPING", "Worker could not start"));
            }
            log.error("AI dispatch failed for lane {} exceptionType={}", types, failure.getClass().getSimpleName());
        }
    }

    private void execute(AiJob job) {
        // ------------- [1]. Find the handler -------------
        long start = System.nanoTime();
        AiJobHandler handler = handlers.get(job.getJobType().name());
        AiJobHandler.Outcome outcome;
        try {
            // ------------- [2]. Expired jobs fail, jobs wait while the AI service is down, others run -------------
            if (job.getCreatedAt() != null
                    && Duration.between(job.getCreatedAt(), clock.instant()).compareTo(EXPIRY) > 0) {
                outcome = AiJobHandler.Outcome.permanentFailure("AI_JOB_EXPIRED",
                        "Processing could not start within its time budget");
            } else if (readiness != null && !readiness.isLive()) {
                queue.defer(job.getId(), job.getStartedAt(), Duration.ofSeconds(10));
                return;
            } else
                outcome = handler == null
                        ? AiJobHandler.Outcome.permanentFailure("AI_JOB_NO_HANDLER", "No handler registered")
                        : handler.run(job.getId(), job.getTargetId(), job.getInputPayload());
            // ------------- [3]. Too slow counts as a transient failure -------------
            if (Duration.ofNanos(System.nanoTime() - start).compareTo(maxRun) > 0) {
                outcome = AiJobHandler.Outcome.transientFailure("AI_JOB_DEADLINE",
                        "Processing exceeded its time budget");
            }
        } catch (RuntimeException failure) {
            // ------------- [4]. The handler threw -------------
            log.error("AI computation failed id={} exceptionType={}", job.getId(), failure.getClass().getSimpleName());
            outcome = AiJobHandler.Outcome.transientFailure("AI_JOB_HANDLER_ERROR", "Processing failed");
        }
        // ------------- [5]. Record the outcome and apply it -------------
        AiJobHandler.Outcome result = outcome;
        try {
            if (queue.recordAndCheckGaveUp(job.getId(), job.getStartedAt(), result, () -> {
                if (handler != null)
                    handler.onSucceeded(job.getTargetId(), job.getInputPayload(), result.outputPayload());
            }))
                gaveUp(job, result.errorCode());
        } catch (RuntimeException failure) {
            log.error("AI completion failed id={} exceptionType={}", job.getId(), failure.getClass().getSimpleName());
        } finally {
            // ------------- [6]. Log how the attempt went -------------
            log.info("AI attempt finished id={} type={} durationMs={} success={}", job.getId(), job.getJobType(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), result.success());
        }
    }

    private void renew() {
        running.values().forEach(active -> {
            if (Duration.ofNanos(System.nanoTime() - active.started()).compareTo(maxRun) >= 0)
                return;
            try {
                queue.heartbeat(active.job().getId(), active.job().getStartedAt(), lockTimeout);
            } catch (RuntimeException failure) {
                log.warn("AI heartbeat failed id={}", active.job().getId());
            }
        });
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
