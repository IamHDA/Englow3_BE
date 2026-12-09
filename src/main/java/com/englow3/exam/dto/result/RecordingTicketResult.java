package com.englow3.exam.dto.result;

import java.time.Instant;
import java.util.UUID;

public record RecordingTicketResult(UUID uploadId, String uploadUrl, String contentType, long contentLength,
        int maximumSeconds, Instant expiresAt) {
}
