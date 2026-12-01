package com.englow3.exam.service;

import java.time.Instant;
import java.util.UUID;

public interface ExamRecordingService {
    Upload ticket(UUID attemptId, UUID questionId, long contentLength);

    void seal(UUID attemptId, UUID uploadId);

    record Upload(UUID uploadId, String uploadUrl, String contentType, long contentLength, int maximumSeconds,
            Instant expiresAt) {
    }
}
