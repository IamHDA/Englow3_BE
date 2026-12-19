package com.englow3.flashcard.dto.response;

import java.util.UUID;

import com.englow3.flashcard.dto.result.PersonalCardImportResult;

public record PersonalCardImportResponse(UUID setId, int importedCount, int skippedCount) {

    public static PersonalCardImportResponse from(PersonalCardImportResult result) {
        return new PersonalCardImportResponse(result.setId(), result.importedCount(), result.skippedCount());
    }
}
