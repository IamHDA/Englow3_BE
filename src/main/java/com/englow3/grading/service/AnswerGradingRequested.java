package com.englow3.grading.service;

import java.util.UUID;

/** A grading has been saved and is waiting to be marked. Delivered after the transaction that saved it commits. */
public record AnswerGradingRequested(UUID gradingId) {
}
