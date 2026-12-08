package com.englow3.flashcard.dto.request;

import com.englow3.flashcard.entity.ReviewRating;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record RateFlashcardRequest(@NotNull ReviewRating rating, @PositiveOrZero @Max(3600) int timeSpentSeconds) {
}
