package com.englow3.exam.dto.result;

import java.time.Instant;
import java.util.UUID;

/**
 * @param uploadId
 *            names the recording when sealing it; the question's own id
 * @param uploadUrl
 *            a presigned PUT straight to object storage, signed for the content type and length asked for: the browser
 *            must send exactly those
 * @param maximumSeconds
 *            how long the recording may last, by the question's task type
 * @param expiresAt
 *            when the URL stops working, so the client can ask again rather than fail on an expired one
 */
public record RecordingTicketResult(UUID uploadId, String uploadUrl, String contentType, long contentLength,
        int maximumSeconds, Instant expiresAt) {
}
