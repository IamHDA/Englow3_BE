package com.englow3.tutor.entity;

import java.time.Instant;
import java.util.UUID;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

@Entity
@Table(name = "tutor_conversations")
@Getter
public class TutorConversation {

    private static final int MAX_TITLE_LENGTH = 200;

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(nullable = false)
    private String title;

    @Column
    private String topic;

    @Column(name = "use_learning_context", nullable = false)
    private boolean useLearningContext = true;
    private UUID examAttemptId;
    private UUID examQuestionId;

    public void linkSubmittedExam(UUID attemptId, UUID questionId) {
        if ((attemptId == null) != (questionId == null))
            throw new BadRequestException("TUTOR_CONTEXT_INVALID", "Choose both exam attempt and question");
        if (attemptId == null)
            return;
        if (examAttemptId != null && (!examAttemptId.equals(attemptId) || !examQuestionId.equals(questionId)))
            throw new ConflictException("TUTOR_CONTEXT_CHANGE", "Start a new conversation for another exam question");
        examAttemptId = attemptId;
        examQuestionId = questionId;
    }

    public void configureLearningContext(boolean enabled) {
        useLearningContext = enabled;
    }

    @Column(name = "last_message_at", nullable = false)
    private Instant lastMessageAt;

    @Column(name = "message_count", nullable = false)
    private int messageCount;

    @Column(name = "archived_at")
    private Instant archivedAt;

    @Column(name = "created_at", insertable = false, updatable = false)
    @Generated(event = EventType.INSERT)
    private Instant createdAt;

    protected TutorConversation() {
    }

    public static TutorConversation start(UUID userId, String firstMessage, String topic, Instant now) {
        requireMessage(firstMessage);

        TutorConversation conversation = new TutorConversation();
        conversation.id = UUID.randomUUID();
        conversation.userId = userId;
        conversation.title = titleFrom(firstMessage);
        conversation.topic = topic;
        conversation.lastMessageAt = now;
        conversation.messageCount = 0;
        return conversation;
    }

    public void recordTurn(Instant now) {
        requireOpen();
        this.messageCount++;
        this.lastMessageAt = now;
    }

    public void archive(Instant now) {
        if (archivedAt != null) {
            throw new ConflictException("TUTOR_CONVERSATION_ALREADY_ARCHIVED", "This conversation is already archived");
        }
        this.archivedAt = now;
    }

    public boolean isArchived() {
        return archivedAt != null;
    }

    public void rename(String title) {
        if (title == null || title.isBlank() || title.strip().length() > MAX_TITLE_LENGTH) {
            throw new BadRequestException("TUTOR_TITLE_INVALID", "Use a title between 1 and 200 characters");
        }
        this.title = title.strip();
    }

    public void restore() {
        archivedAt = null;
    }

    private void requireOpen() {
        if (isArchived()) {
            throw new ConflictException("TUTOR_CONVERSATION_ARCHIVED",
                    "This conversation has been archived and cannot take new messages");
        }
    }

    static void requireMessage(String message) {
        if (message == null || message.isBlank()) {
            throw new BadRequestException("TUTOR_MESSAGE_EMPTY", "A message needs something in it");
        }
    }

    private static String titleFrom(String firstMessage) {
        String firstLine = firstMessage.strip().lines().findFirst().orElse("").strip();
        if (firstLine.length() <= MAX_TITLE_LENGTH) {
            return firstLine;
        }

        String cut = firstLine.substring(0, MAX_TITLE_LENGTH - 1);
        int lastSpace = cut.lastIndexOf(' ');
        return (lastSpace > MAX_TITLE_LENGTH / 2 ? cut.substring(0, lastSpace) : cut) + "…";
    }
}
