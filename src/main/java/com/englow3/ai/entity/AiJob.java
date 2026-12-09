package com.englow3.ai.entity;

import java.time.Instant;
import java.util.UUID;

import com.englow3.ai.service.RetryBackoff;
import com.englow3.shared.error.ConflictException;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "ai_jobs")
@Getter
public class AiJob {

    @Column(name = "queue_scope", nullable = false, updatable = false)
    private String queueScope = "testing";

    public void scopeTo(String scope) {
        if (status != AiJobStatus.PENDING || scope == null || !scope.matches("[A-Za-z0-9_-]{1,60}")) {
            throw new IllegalArgumentException("Invalid queue scope");
        }
        queueScope = scope;
    }

    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "job_type", nullable = false, updatable = false)
    private AiJobType jobType;

    @Column(name = "target_type", nullable = false, updatable = false)
    private String targetType;

    @Column(name = "target_id", nullable = false, updatable = false)
    private UUID targetId;

    @Column(name = "requested_by_user_id", updatable = false)
    private UUID requestedByUserId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AiJobStatus status;

    @Column(name = "provider_name", nullable = false)
    private String providerName;

    @Column(name = "model_name", nullable = false)
    private String modelName;

    @Column(name = "prompt_version", nullable = false)
    private String promptVersion;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "input_payload", nullable = false, columnDefinition = "jsonb")
    private String inputPayload;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "output_payload", columnDefinition = "jsonb")
    private String outputPayload;

    @Column(name = "idempotency_key", nullable = false, unique = true, updatable = false)
    private String idempotencyKey;

    @Column(name = "retry_count", nullable = false)
    private short retryCount;

    @Column(name = "max_retry_count", nullable = false)
    private short maxRetryCount;

    @Column(name = "error_code")
    private String errorCode;

    @Column(name = "error_message")
    private String errorMessage;

    @Column(name = "next_retry_at")
    private Instant nextRetryAt;

    public void deferRetry(Instant until) {
        if (status == AiJobStatus.PENDING && (nextRetryAt == null || until.isAfter(nextRetryAt)))
            nextRetryAt = until;
    }

    public void releaseUntil(Instant until) {
        if (status != AiJobStatus.RUNNING)
            throw new IllegalStateException("Only a running claim can be deferred");
        status = AiJobStatus.PENDING;
        nextRetryAt = until;
        leaseUntil = null;
    }

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "lease_until")
    private Instant leaseUntil;

    public void renewLease(Instant until) {
        if (status != AiJobStatus.RUNNING) {
            throw new IllegalStateException("Only a running job has a lease");
        }
        this.leaseUntil = until;
    }

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    protected AiJob() {
    }

    public static AiJob pending(AiJobType jobType, String targetType, UUID targetId, String providerName,
            String modelName, String promptVersion, String inputPayload, String idempotencyKey, short maxRetryCount) {
        return pending(jobType, targetType, targetId, providerName, modelName, promptVersion, inputPayload,
                idempotencyKey, maxRetryCount, null);
    }

    public static AiJob pending(AiJobType jobType, String targetType, UUID targetId, String providerName,
            String modelName, String promptVersion, String inputPayload, String idempotencyKey, short maxRetryCount,
            UUID requestedByUserId) {
        AiJob job = new AiJob();
        job.requestedByUserId = requestedByUserId;
        job.id = UUID.randomUUID();
        job.jobType = jobType;
        job.targetType = targetType;
        job.targetId = targetId;
        job.status = AiJobStatus.PENDING;
        job.providerName = providerName;
        job.modelName = modelName;
        job.promptVersion = promptVersion;
        job.inputPayload = inputPayload;
        job.idempotencyKey = idempotencyKey;
        job.retryCount = 0;
        job.maxRetryCount = maxRetryCount;
        return job;
    }

    public void claim(Instant now) {
        if (status != AiJobStatus.PENDING) {
            throw new ConflictException("AI_JOB_NOT_PENDING",
                    "Only a pending job can be claimed; this one is %s".formatted(status));
        }
        this.status = AiJobStatus.RUNNING;
        this.startedAt = now;
    }

    public void succeed(String outputPayload, Instant now) {
        this.status = AiJobStatus.SUCCEEDED;
        this.outputPayload = outputPayload;
        this.completedAt = now;
        this.errorCode = null;
        this.errorMessage = null;
        this.nextRetryAt = null;
    }

    public void fail(String errorCode, String errorMessage, boolean retryable, Instant now) {
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;

        if (!retryable || retryCount + 1 >= maxRetryCount) {
            this.status = AiJobStatus.FAILED;
            this.completedAt = now;
            this.nextRetryAt = null;
        } else {
            this.status = AiJobStatus.PENDING;
            this.nextRetryAt = now.plus(RetryBackoff.delayAfter(retryCount));
        }
        this.retryCount = (short) (retryCount + 1);
    }

    public void reclaim(Instant now) {
        if (status != AiJobStatus.RUNNING) {
            throw new ConflictException("AI_JOB_NOT_RUNNING",
                    "Only a running job can be reclaimed; this one is %s".formatted(status));
        }
        fail("AI_JOB_STALLED", "Reclaimed after the worker lock expired", true, now);
    }

    public boolean finished() {
        return status == AiJobStatus.SUCCEEDED || status == AiJobStatus.FAILED;
    }

    public void purgeContent(Instant now) {
        inputPayload = "{}";
        outputPayload = null;
        if (!finished()) {
            status = AiJobStatus.FAILED;
            completedAt = now;
            errorCode = "AI_CONTENT_REMOVED";
        }
        errorMessage = null;
        nextRetryAt = null;
        leaseUntil = null;
    }
}
