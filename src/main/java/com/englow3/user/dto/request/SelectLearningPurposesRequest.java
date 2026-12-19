package com.englow3.user.dto.request;

import java.util.Set;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

public record SelectLearningPurposesRequest(@NotEmpty Set<@NotNull Integer> purposeIds,
        @Schema(nullable = true, description = "The purpose that comes first; required when more than one is chosen") Integer primaryPurposeId) {
}
