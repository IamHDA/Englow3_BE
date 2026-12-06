package com.englow3.user.dto.request;

import java.util.Set;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

/**
 * Whether {@code primaryPurposeId} is required depends on how many purposes are chosen - a cross-field rule kept in
 * {@code User.selectLearningPurposes}.
 */
public record SelectLearningPurposesRequest(@NotEmpty Set<@NotNull Integer> purposeIds,
        @Schema(nullable = true, description = "The purpose that comes first; required when more than one is chosen") Integer primaryPurposeId) {
}
