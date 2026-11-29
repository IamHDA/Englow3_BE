package com.englow3.grading.dto.command;

import java.util.UUID;

/**
 * @param expectedRevision
 *            the revision the administrator was looking at; the assignment is refused if another has been made since
 * @param reviewerId
 *            the staff member or administrator who is asked to mark it
 * @param assignedBy
 *            the administrator making the assignment
 * @param note
 *            why, kept as the audit reason
 */
public record AssignReviewerCommand(UUID answerId, int expectedRevision, UUID reviewerId, UUID assignedBy,
        String note) {
}
