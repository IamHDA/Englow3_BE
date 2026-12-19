package com.englow3.grading.dto.request;

import jakarta.validation.constraints.Min;

public record RequestAiDraftRequest(@Min(1) int revision) {
}
