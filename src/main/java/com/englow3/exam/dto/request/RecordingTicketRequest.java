package com.englow3.exam.dto.request;

import java.util.UUID;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record RecordingTicketRequest(@NotNull UUID questionId, @Min(32_044) @Max(10_485_760) long contentLength) {
}
