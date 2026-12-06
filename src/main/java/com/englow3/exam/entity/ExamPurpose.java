package com.englow3.exam.entity;

/**
 * The learners a {@link ExamType#LEVEL_CHECK} paper is written for, by their learning purpose: the same levels, set in
 * the situations those learners meet. A paper without one is the general paper. There is no certificate purpose here:
 * certificate learners take the placement test, never a level check.
 */
public enum ExamPurpose {
    COMMUNICATION, WORK, STUDY_ABROAD, SCHOOL, TRAVEL
}
