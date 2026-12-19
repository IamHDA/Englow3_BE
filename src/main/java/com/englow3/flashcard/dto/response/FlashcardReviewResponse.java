package com.englow3.flashcard.dto.response;

import java.time.Instant;
import java.util.UUID;

import com.englow3.flashcard.dto.result.FlashcardReviewResult;
import com.englow3.flashcard.entity.FlashcardReviewStatus;

public record FlashcardReviewResponse(UUID flashcardId, FlashcardReviewStatus status, int repetitions, int intervalDays,
        Instant dueAt, int lapseCount, int xpAwarded) {

    public static FlashcardReviewResponse from(FlashcardReviewResult result) {
        return new FlashcardReviewResponse(result.flashcardId(), result.status(), result.repetitions(),
                result.intervalDays(), result.dueAt(), result.lapseCount(), result.xpAwarded());
    }
}
