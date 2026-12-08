package com.englow3.exam.dto.command;

import java.util.UUID;

public record RejectExamCommand(UUID examId, String note) {
}
