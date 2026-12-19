package com.englow3.exam.dto.request;

import jakarta.validation.constraints.*;

public record CompleteExamMediaUploadRequest(@NotBlank @Size(max = 500) String objectKey) {
}
