package com.englow3.flashcard.dto.command;

import java.util.List;

/** A validated, service-facing batch to append to a learner's personal set. */
public record ImportPersonalCardsCommand(List<PersonalCardCommand> cards, PersonalCardDuplicatePolicy duplicatePolicy) {

    public ImportPersonalCardsCommand {
        cards = List.copyOf(cards);
        duplicatePolicy = duplicatePolicy == null ? PersonalCardDuplicatePolicy.KEEP : duplicatePolicy;
    }
}
