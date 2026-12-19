package com.englow3.authoringdraft.dto.response;

import java.time.Instant;

import com.englow3.authoringdraft.dto.result.SavedAuthoringDraftResult;

public record SavedAuthoringDraftResponse(long version, Instant savedAt) {

    public static SavedAuthoringDraftResponse from(SavedAuthoringDraftResult result) {
        return new SavedAuthoringDraftResponse(result.version(), result.savedAt());
    }
}
