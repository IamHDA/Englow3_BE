package com.englow3.grading.dto.command;

import java.util.UUID;

/**
 * @param expectedRevision
 *            the revision the caller was looking at; the assignment is refused if another has been made since
 * @param expectedAssignee
 *            who held the grading when the caller looked, null when nobody did; refused if someone else holds it now
 * @param reviewerId
 *            the staff member or administrator who is asked to mark it
 * @param assignedBy
 *            who is making the assignment; staff may only assign themselves
 * @param note
 *            why, kept as the audit reason
 */
public record AssignReviewerCommand(UUID answerId, int expectedRevision, UUID expectedAssignee, UUID reviewerId,
        UUID assignedBy, String note) {
}
