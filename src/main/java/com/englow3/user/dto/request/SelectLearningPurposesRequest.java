package com.englow3.user.dto.request;

import java.util.Set;

import com.englow3.user.entity.WorkField;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Which of these fields are required depends on the purposes chosen - a cross-field rule kept in
 * {@code User.selectLearningPurposes}.
 */
public record SelectLearningPurposesRequest(@NotEmpty Set<@NotNull Integer> purposeIds,
        @Schema(nullable = true, description = "The purpose that comes first; required when more than one is chosen") Integer primaryPurposeId,
        @Schema(nullable = true, description = "Required with the WORK purpose, refused without it") WorkField workField,
        @Schema(nullable = true, description = "The learner's own words for an OTHER work field") @Size(max = 100) String workFieldOther) {
}
