package com.englow3.flashcard.dto.command;

/** How a personal-card import treats exact term/meaning pairs already present in the set. */
public enum PersonalCardDuplicatePolicy {
    KEEP, SKIP_EXACT
}
