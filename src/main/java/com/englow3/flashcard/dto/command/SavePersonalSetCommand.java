package com.englow3.flashcard.dto.command;

import java.util.List;
import java.util.UUID;

import com.englow3.flashcard.entity.FlashcardSetVisibility;

public record SavePersonalSetCommand(String name, String description, String topic, String targetLevel,
        FlashcardSetVisibility visibility, List<UUID> friendIds, List<PersonalCardCommand> cards, Long version) {

    public SavePersonalSetCommand {
        friendIds = friendIds == null ? List.of() : List.copyOf(friendIds);
        cards = cards == null ? List.of() : List.copyOf(cards);
    }
}
