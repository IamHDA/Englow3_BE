package com.englow3.authoringdraft.dto.result;

import java.time.Instant;
import java.util.UUID;

import com.englow3.authoringdraft.api.DraftContentType;

public record AuthoringDraftSummaryResult(DraftContentType type, UUID contentId, Instant savedAt) {
}
