package com.englow3.flashcard.entity;

public enum ReviewRating {
    AGAIN, HARD, GOOD, EASY;

    public boolean isFailure() {
        return this == AGAIN;
    }
}
