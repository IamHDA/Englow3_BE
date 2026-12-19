package com.englow3.grading.dto.command;

import java.util.UUID;

public record RequestAiDraftCommand(UUID answerId, int expectedRevision, UUID requestedBy) {
}
