package com.englow3.grading.dto.command;

import java.util.UUID;

public record AssignReviewerCommand(UUID answerId, int expectedRevision, UUID expectedAssignee, UUID reviewerId,
        UUID assignedBy, String note) {
}
