package com.englow3.dictation.dto.response;

import java.util.List;
import com.englow3.dictation.dto.result.DictationCatalogueResult;
import io.swagger.v3.oas.annotations.media.Schema;

public record DictationCatalogueResponse(List<DictationLessonResponse> items, int page, int size, long totalItems,
        int totalPages, @Schema(nullable = true) DictationLessonResponse continueLesson) {
    public static DictationCatalogueResponse from(DictationCatalogueResult result) {
        var p = result.page();
        return new DictationCatalogueResponse(p.getContent().stream().map(DictationLessonResponse::from).toList(),
                p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages(),
                result.continueLesson() == null ? null : DictationLessonResponse.from(result.continueLesson()));
    }
}
