package com.englow3.dictation.dto.result;

import java.util.List;

import com.englow3.dictation.helper.DictationImport;

public record DictationImportResult(boolean committed, int acceptedCount, int sentenceCount, int rejectedCount,
        List<DictationImport.Rejection> rejections) {

    public static DictationImportResult of(DictationImport.Report report, boolean committed) {
        return new DictationImportResult(committed, report.acceptedCount(), report.sentenceCount(),
                report.rejectedCount(), report.rejections());
    }
}
