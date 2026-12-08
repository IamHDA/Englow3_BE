package com.englow3.tutor.entity;

import java.time.Instant;
import java.util.UUID;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import java.util.Objects;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.generator.EventType;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "tutor_messages")
@Getter
public class TutorMessage {
    @Column(name = "is_summary", nullable = false)
    private boolean summary;

    public void markSummary() {
        summary = true;
    }

    @Id
    private UUID id;

    @Column(name = "tutor_conversation_id", nullable = false, updatable = false)
    private UUID tutorConversationId;

    @Column(name = "order_no", nullable = false, updatable = false)
    private int orderNo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private TutorMessageRole role;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TutorMessageStatus status;

    @Column
    private String content;

    @Column(name = "error_code")
    private String errorCode;

    @Column
    private String model;

    @Column(name = "prompt_version")
    private String promptVersion;

    @Column(name = "input_tokens")
    private Integer inputTokens;

    @Column(name = "output_tokens")
    private Integer outputTokens;

    @Column(name = "reported_at")
    private Instant reportedAt;

    @Column(name = "created_at", insertable = false, updatable = false)
    @Generated(event = EventType.INSERT)
    private Instant createdAt;

    @Column(name = "answered_at")
    private Instant answeredAt;

    @Column(nullable = false)
    private int revision;
    @Column(name = "restart_count", nullable = false)
    private int restartCount;

    @Column
    private String correction;

    @Column(name = "report_status")
    private String reportStatus;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "sources_json", columnDefinition = "jsonb", nullable = false)
    private String sourcesJson = "[]";

    public void attachSources(String json) {
        requirePending("given source context");
        sourcesJson = json;
    }

    public void reviewed(String status, String correction) {
        this.reportStatus = status;
        this.correction = correction;
    }

    @Column(name = "stream_epoch")
    private UUID streamEpoch;

    public UUID startStream(int expectedRevision) {
        if (status != TutorMessageStatus.PENDING || revision != expectedRevision)
            return null;
        streamEpoch = UUID.randomUUID();
        content = "";
        return streamEpoch;
    }

    public boolean partial(int expectedRevision, UUID epoch, String text) {
        if (status != TutorMessageStatus.PENDING || revision != expectedRevision || !Objects.equals(streamEpoch, epoch))
            return false;
        if (text.length() > 200000)
            throw new IllegalArgumentException("Reply too large");
        content = text;
        return true;
    }

    protected TutorMessage() {
    }

    public static TutorMessage fromLearner(UUID conversationId, int orderNo, String content) {
        TutorConversation.requireMessage(content);

        TutorMessage message = new TutorMessage();
        message.id = UUID.randomUUID();
        message.tutorConversationId = conversationId;
        message.orderNo = orderNo;
        message.role = TutorMessageRole.USER;
        message.status = TutorMessageStatus.READY;
        message.content = content.strip();
        return message;
    }

    public static TutorMessage awaitingReply(UUID conversationId, int orderNo) {
        TutorMessage message = new TutorMessage();
        message.id = UUID.randomUUID();
        message.tutorConversationId = conversationId;
        message.orderNo = orderNo;
        message.role = TutorMessageRole.ASSISTANT;
        message.status = TutorMessageStatus.PENDING;
        return message;
    }

    public void answer(String content, String model, String promptVersion, Integer inputTokens, Integer outputTokens,
            Instant now) {
        // ------------- [1]. Only a pending reply with real content -------------
        requirePending("answered");
        if (content == null || content.isBlank()) {
            throw new BadRequestException("TUTOR_REPLY_EMPTY", "The tutor returned nothing to show");
        }

        // ------------- [2]. Store the answer and mark it ready -------------
        this.content = content.strip();
        this.model = model;
        this.promptVersion = promptVersion;
        this.inputTokens = inputTokens;
        this.outputTokens = outputTokens;
        this.status = TutorMessageStatus.READY;
        this.answeredAt = now;
        this.errorCode = null;
    }

    public void fail(String errorCode, Instant now) {
        requirePending("failed");
        this.status = TutorMessageStatus.FAILED;
        this.errorCode = errorCode;
        this.answeredAt = now;
    }

    public void report(Instant now) {
        if (role != TutorMessageRole.ASSISTANT) {
            throw new ConflictException("TUTOR_MESSAGE_NOT_REPORTABLE", "Only the tutor's own answers can be reported");
        }
        if (status != TutorMessageStatus.READY) {
            throw new ConflictException("TUTOR_MESSAGE_NOT_ANSWERED",
                    "There is no answer here to report; this turn is %s".formatted(status));
        }
        this.reportedAt = now;
        this.reportStatus = "OPEN";
    }

    public void restart(boolean regenerate) {
        // ------------- [1]. Regenerate a ready reply, or retry a failed or cancelled one, at most three times
        // -------------
        if (role != TutorMessageRole.ASSISTANT || (regenerate ? status != TutorMessageStatus.READY
                : status != TutorMessageStatus.FAILED && status != TutorMessageStatus.CANCELLED)) {
            throw new ConflictException("TUTOR_REPLY_NOT_RETRYABLE", "This reply cannot be restarted");
        }
        if (restartCount >= 3) {
            throw new ConflictException("TUTOR_RETRY_LIMIT", "Start a new question after three restarts");
        }
        // ------------- [2]. New revision, back to pending, everything about the old answer cleared -------------
        revision++;
        restartCount++;
        streamEpoch = null;
        status = TutorMessageStatus.PENDING;
        content = null;
        model = null;
        errorCode = null;
        inputTokens = null;
        outputTokens = null;
        answeredAt = null;
        reportedAt = null;
        reportStatus = null;
        correction = null;
        sourcesJson = "[]";
    }

    public void cancel(Instant now) {
        requirePending("cancelled");
        status = TutorMessageStatus.CANCELLED;
        answeredAt = now;
        errorCode = null;
    }

    public void selectAnswer(String text, String model, Integer input, Integer output, String sources,
            String correction, Instant now) {
        // ------------- [1]. Only a finished tutor reply -------------
        if (role != TutorMessageRole.ASSISTANT || status == TutorMessageStatus.PENDING)
            throw new ConflictException("TUTOR_HISTORY_UNAVAILABLE", "Wait for this reply to finish");
        // ------------- [2]. New revision carrying the chosen earlier answer -------------
        revision++;
        content = text;
        status = TutorMessageStatus.READY;
        this.model = model;
        inputTokens = input;
        outputTokens = output;
        sourcesJson = sources;
        this.correction = correction;
        reportStatus = correction == null ? null : "RESOLVED";
        reportedAt = null;
        errorCode = null;
        streamEpoch = null;
        answeredAt = now;
    }

    private void requirePending(String verb) {
        if (status != TutorMessageStatus.PENDING) {
            throw new ConflictException("TUTOR_MESSAGE_NOT_PENDING",
                    "Only a turn still waiting can be %s; this one is %s".formatted(verb, status));
        }
    }
}
