package com.englow3.flashcard.dto.command;

import java.util.Locale;

import com.englow3.shared.error.BadRequestException;

public enum FlashcardSetScope {
    CATALOGUE, MINE, COMMUNITY;

    public static FlashcardSetScope parse(String value) {
        if (value == null || value.isBlank()) {
            return CATALOGUE;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            throw new BadRequestException("FLASHCARD_SCOPE_INVALID", "Unknown flashcard set scope");
        }
    }
}
