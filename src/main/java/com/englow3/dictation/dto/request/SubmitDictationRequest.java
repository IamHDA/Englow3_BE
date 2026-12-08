package com.englow3.dictation.dto.request;

import jakarta.validation.constraints.Size;
import java.util.UUID;

public record SubmitDictationRequest(@Size(max = 2000) String response, UUID submissionId) {
}
