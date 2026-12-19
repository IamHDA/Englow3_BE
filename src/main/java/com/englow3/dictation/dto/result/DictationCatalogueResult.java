package com.englow3.dictation.dto.result;

import org.springframework.data.domain.Page;

public record DictationCatalogueResult(Page<DictationLessonSummaryResult> page,
        DictationLessonSummaryResult continueLesson) {
}
