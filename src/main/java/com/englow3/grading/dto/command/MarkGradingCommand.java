package com.englow3.grading.dto.command;

import java.util.UUID;

/**
 * @param expectedRevision
 *            the revision the reviewer was looking at; the marking is refused if another has been made since
 * @param reviewerId
 *            the person marking
 * @param transcript
 *            what was said, for SPEAKING; may be null
 */
public record MarkGradingCommand(UUID answerId, int expectedRevision, UUID reviewerId, String report, String transcript,
        String note) {
}
