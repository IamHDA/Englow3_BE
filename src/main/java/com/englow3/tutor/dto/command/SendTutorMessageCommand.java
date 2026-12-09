package com.englow3.tutor.dto.command;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record SendTutorMessageCommand(UUID conversationId, @NotBlank @Size(max = 4_000) String message,
        @Size(max = 60) String topic, UUID clientMessageId, @Size(max = 30) String mode, Boolean personalized,
        UUID examAttemptId, UUID examQuestionId) {

    public SendTutorMessageCommand(UUID conversationId, String message, String topic, UUID clientMessageId, String mode,
            Boolean personalized) {
        this(conversationId, message, topic, clientMessageId, mode, personalized, null, null);
    }

    public SendTutorMessageCommand(UUID conversationId, String message, String topic) {
        this(conversationId, message, topic, null, null, null, null, null);
    }
}
