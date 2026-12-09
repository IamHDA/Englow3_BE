package com.englow3.authoringdraft.dto.response;

import java.time.Instant;
import java.util.UUID;

import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.authoringdraft.dto.result.AuthoringDraftSummaryResult;

import io.swagger.v3.oas.annotations.media.Schema;

/** {@code contentId} is null for content the author is still creating. */
public record AuthoringDraftSummaryResponse(DraftContentType type, @Schema(nullable = true) UUID contentId,
        Instant savedAt) {

    public static AuthoringDraftSummaryResponse from(AuthoringDraftSummaryResult result) {
        return new AuthoringDraftSummaryResponse(result.type(), result.contentId(), result.savedAt());
    }
}
