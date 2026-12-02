package com.englow3.roadmap.entity;

/**
 * The kinds of content a roadmap can schedule. Each names a table owned by another module: {@code EXAM_PART} is a
 * {@code section_parts} row (a Writing or Speaking part of an IELTS paper).
 */
public enum RoadmapContentKind {
    FLASHCARD_SET, DICTATION_LESSON, QUIZ, SPEAKING_PROMPT,
    /**
     * Legacy: only rows written before D-EXAM-1 step 5d. Never offered or written now; reads skip it (step 7 removes
     * it).
     */
    ASSESSMENT_TASK, EXAM_PART;

    /** A kind that old rows may still carry but no plan offers any more. */
    public boolean isLegacy() {
        return this == ASSESSMENT_TASK;
    }
}
