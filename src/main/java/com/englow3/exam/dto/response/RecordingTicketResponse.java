package com.englow3.exam.dto.response;

import com.englow3.exam.dto.result.RecordingTicketResult;

public record RecordingTicketResponse(String uploadUrl, long expiresInSeconds) {

    public static RecordingTicketResponse from(RecordingTicketResult result) {
        return new RecordingTicketResponse(result.uploadUrl(), result.expiresInSeconds());
    }
}
