package com.englow3.flashcard.dto.command;

import java.util.List;

public record ImportPersonalCardsCommand(List<PersonalCardCommand> cards, PersonalCardDuplicatePolicy duplicatePolicy) {

    public ImportPersonalCardsCommand {
        cards = List.copyOf(cards);
        duplicatePolicy = duplicatePolicy == null ? PersonalCardDuplicatePolicy.KEEP : duplicatePolicy;
    }
}
