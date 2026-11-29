package com.englow3.exam.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** What the browser is about to upload; the service checks it against the recording limits. */
public record RecordingTicketRequest(@NotBlank String contentType, @NotNull Long contentLength) {
}
