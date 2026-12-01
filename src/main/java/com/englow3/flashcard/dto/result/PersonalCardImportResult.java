package com.englow3.flashcard.dto.result;

import java.util.UUID;

public record PersonalCardImportResult(UUID setId, int importedCount, int skippedCount) {
}
