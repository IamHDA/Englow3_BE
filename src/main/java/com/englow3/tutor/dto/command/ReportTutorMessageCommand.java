package com.englow3.tutor.dto.command;

import jakarta.validation.constraints.Size;

public record ReportTutorMessageCommand(@Size(max = 2_000) String note) {
}
