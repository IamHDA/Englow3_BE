package com.englow3.exam.dto.request;

import jakarta.validation.constraints.*;

public record ExamMediaUploadRequest(@NotBlank String contentType, @Min(12) @Max(52428800) long contentLength) {
}
