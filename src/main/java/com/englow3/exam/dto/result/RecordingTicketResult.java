package com.englow3.exam.dto.result;

/**
 * @param uploadUrl
 *            a presigned PUT straight to object storage, signed for the content type and length asked for: the browser
 *            must send exactly those
 * @param expiresInSeconds
 *            how long the URL works, so the client can ask again rather than fail on an expired one
 */
public record RecordingTicketResult(String uploadUrl, long expiresInSeconds) {
}
