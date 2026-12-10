package com.englow3.authoringdraft.dto.result;

import java.time.Instant;

import tools.jackson.databind.JsonNode;

public record AuthoringDraftResult(long version, Instant savedAt, JsonNode document) {
}
