package com.englow3.exam.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RejectExamRequest(@NotBlank @Size(max = 2000) String note) {
}
