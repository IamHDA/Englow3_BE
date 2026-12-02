package com.englow3.grading.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Used for a review and for an administrator's correction, which ignores {@code transcript}. */
public record ReviewGradingRequest(@Min(1) int revision, @NotBlank @Size(max = 24000) String report,
        @Size(max = 30000) String transcript, @NotBlank @Size(max = 2000) String note) {
}
