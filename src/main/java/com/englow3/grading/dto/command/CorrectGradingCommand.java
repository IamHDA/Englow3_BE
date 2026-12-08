package com.englow3.grading.dto.command;

import java.util.UUID;

public record CorrectGradingCommand(UUID answerId, int expectedRevision, UUID correctedBy, String report, String note) {
}
