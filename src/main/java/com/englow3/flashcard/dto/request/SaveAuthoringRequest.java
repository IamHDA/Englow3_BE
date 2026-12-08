package com.englow3.flashcard.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record SaveAuthoringRequest(@PositiveOrZero Long version, @NotNull @Valid CreateFlashcardSetRequest metadata,
        @NotNull @Valid AddFlashcardsRequest content) {
}
