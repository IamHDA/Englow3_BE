package com.englow3.authoringdraft.dto.projection;

import java.time.Instant;
import java.util.UUID;

import com.englow3.authoringdraft.api.DraftContentType;

public record AuthoringDraftSummaryRow(DraftContentType contentType, UUID contentId, Instant savedAt) {
}
