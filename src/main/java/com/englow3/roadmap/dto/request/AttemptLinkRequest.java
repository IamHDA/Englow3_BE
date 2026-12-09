package com.englow3.roadmap.dto.request;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;

public record AttemptLinkRequest(@NotNull UUID attemptId) {
}
