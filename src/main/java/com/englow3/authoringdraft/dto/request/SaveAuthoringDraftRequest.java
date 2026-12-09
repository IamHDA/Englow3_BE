package com.englow3.authoringdraft.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;

/**
 * {@code version} is the draft's version the editor holds, null when it has none yet. {@code document} is a JSON
 * object; the service checks that. Not an {@code ObjectNode}: springdoc cannot describe that type and drops the whole
 * request schema.
 */
public record SaveAuthoringDraftRequest(@Schema(nullable = true) Long version, @NotNull JsonNode document) {
}
