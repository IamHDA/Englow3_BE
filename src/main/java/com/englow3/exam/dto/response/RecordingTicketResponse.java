package com.englow3.exam.dto.response;

import java.time.Instant;
import java.util.UUID;

import com.englow3.exam.dto.result.RecordingTicketResult;

public record RecordingTicketResponse(UUID uploadId, String uploadUrl, String contentType, long contentLength,
        int maximumSeconds, Instant expiresAt) {

    public static RecordingTicketResponse from(RecordingTicketResult result) {
        return new RecordingTicketResponse(result.uploadId(), result.uploadUrl(), result.contentType(),
                result.contentLength(), result.maximumSeconds(), result.expiresAt());
    }
}
