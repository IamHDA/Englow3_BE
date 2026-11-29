package com.englow3.grading.dto.command;

import java.util.UUID;

/**
 * @param expectedRevision
 *            the revision the administrator was looking at; the correction is refused if another has been made since
 */
public record CorrectGradingCommand(UUID answerId, int expectedRevision, UUID correctedBy, String report, String note) {
}
