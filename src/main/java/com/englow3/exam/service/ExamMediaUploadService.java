package com.englow3.exam.service;

import java.util.UUID;

/** Direct browser uploads, sealed to a different key before it can be attached to a draft. */
public interface ExamMediaUploadService {
    Ticket ticket(UUID examId, String contentType, long contentLength);

    Media complete(UUID examId, String objectKey);

    record Ticket(String objectKey, String uploadUrl) {
    }

    record Media(String objectKey, String mediaUrl) {
    }
}
