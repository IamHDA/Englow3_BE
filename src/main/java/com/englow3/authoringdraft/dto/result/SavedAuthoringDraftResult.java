package com.englow3.authoringdraft.dto.result;

import java.time.Instant;

public record SavedAuthoringDraftResult(long version, Instant savedAt) {
}
