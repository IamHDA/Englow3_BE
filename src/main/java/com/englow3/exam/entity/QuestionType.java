package com.englow3.exam.entity;

public enum QuestionType {
    SINGLE_CHOICE, MULTIPLE_CHOICE, TEXT_ENTRY, MATCHING, WRITTEN_RESPONSE, SPOKEN_RESPONSE;

    public boolean isProductive() {
        return this == WRITTEN_RESPONSE || this == SPOKEN_RESPONSE;
    }
}
