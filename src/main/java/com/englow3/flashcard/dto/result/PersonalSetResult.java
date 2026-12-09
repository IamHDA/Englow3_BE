package com.englow3.flashcard.dto.result;

import java.util.List;
import java.util.UUID;

import com.englow3.flashcard.entity.FlashcardSetVisibility;

public record PersonalSetResult(UUID id, String name, String description, String topic, String targetLevel,
        FlashcardSetVisibility visibility, long version, List<Person> sharedWith, List<PersonalCardResult> cards) {

    public record Person(UUID id, String displayName, String avatarUrl) {
    }
}
