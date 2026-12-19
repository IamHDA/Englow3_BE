package com.englow3.flashcard.dto.result;

import java.util.List;

import com.englow3.flashcard.helper.FlashcardImport;

public record FlashcardImportResult(boolean committed, int acceptedCount, int rejectedCount,
        List<FlashcardImport.Rejection> rejections) {

    public static FlashcardImportResult of(FlashcardImport.Report report, boolean committed) {
        return new FlashcardImportResult(committed, report.acceptedCount(), report.rejectedCount(),
                report.rejections());
    }
}
