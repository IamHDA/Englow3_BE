package com.englow3.support.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;

public record SupportImageUploadRequest(@NotBlank String contentType, @Min(1) @Max(5242880) long contentLength) {
}
