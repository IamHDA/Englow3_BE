package com.englow3.roadmap.entity;

/**
 * The kinds of content a roadmap can schedule. Each names a table owned by another module: {@code EXAM_PART} is a
 * {@code section_parts} row (a Writing or Speaking part of an IELTS paper).
 */
public enum RoadmapContentKind {
    FLASHCARD_SET, DICTATION_LESSON, QUIZ, SPEAKING_PROMPT, EXAM_PART
}
