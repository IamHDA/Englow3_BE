package com.englow3.exam.helper;

import org.springframework.data.domain.Sort;

import com.englow3.shared.page.StablePage;

public enum ExamCatalogueSort {

    NEWEST, LEVEL_ASC, LEVEL_DESC,
    SCORE_DESC;

    public boolean isPerLearner() {
        return this == SCORE_DESC;
    }

    public Sort toSort() {
        Sort byTitle = StablePage.byTitleNaturally("e", Sort.Direction.ASC);
        return switch (this) {
            case NEWEST -> Sort.by(Sort.Direction.DESC, "createdAt").and(byTitle);
            case LEVEL_ASC -> Sort.by(Sort.Direction.ASC, "targetLevel").and(byTitle);
            case LEVEL_DESC -> Sort.by(Sort.Direction.DESC, "targetLevel").and(byTitle);
            case SCORE_DESC -> byTitle;
        };
    }
}
