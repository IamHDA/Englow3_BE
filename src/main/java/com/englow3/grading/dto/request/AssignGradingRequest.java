package com.englow3.grading.dto.request;

import java.util.UUID;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** {@code expectedAssignee} is who held the grading when the caller looked; null when nobody did. */
public record AssignGradingRequest(@Min(1) int revision, UUID expectedAssignee, @NotNull UUID reviewer,
        @NotBlank @Size(max = 2000) String note) {
}
