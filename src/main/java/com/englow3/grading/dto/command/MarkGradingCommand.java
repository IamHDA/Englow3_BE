package com.englow3.grading.dto.command;

import java.util.UUID;

public record MarkGradingCommand(UUID answerId, int expectedRevision, UUID reviewerId, String report, String transcript,
        String note) {
}
