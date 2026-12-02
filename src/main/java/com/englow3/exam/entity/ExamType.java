package com.englow3.exam.entity;

public enum ExamType {
    PLACEMENT, MOCK,
    /**
     * The learning roadmap's level test: Reading (vocabulary and grammar), Listening and Speaking, of which the learner
     * may skip Speaking. Taken in full only, kept out of the mock-exam library, and never recorded as a placement by
     * the exam module: the roadmap combines the sections' bands into the level.
     */
    LEVEL_CHECK
}
