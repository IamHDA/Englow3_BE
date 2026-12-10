package com.englow3.authoringdraft.dto.response;

import java.time.Instant;

import com.englow3.authoringdraft.dto.result.AuthoringDraftResult;

import tools.jackson.databind.JsonNode;

public record AuthoringDraftResponse(long version, Instant savedAt, JsonNode document) {

    public static AuthoringDraftResponse from(AuthoringDraftResult result) {
        return new AuthoringDraftResponse(result.version(), result.savedAt(), result.document());
    }
}
