package com.englow3.flashcard.dto.request;

import java.util.List;

import com.englow3.flashcard.dto.command.ImportPersonalCardsCommand;
import com.englow3.flashcard.dto.command.PersonalCardDuplicatePolicy;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** A learner's import batch; each card uses the same validation and fields as a manual card. */
public record ImportPersonalCardsRequest(@NotEmpty @Size(max = 500) List<@NotNull @Valid PersonalCardRequest> cards,
        @Schema(defaultValue = "KEEP", requiredMode = Schema.RequiredMode.NOT_REQUIRED) PersonalCardDuplicatePolicy duplicatePolicy) {

    public ImportPersonalCardsCommand toCommand() {
        return new ImportPersonalCardsCommand(cards.stream().map(PersonalCardRequest::toCommand).toList(),
                duplicatePolicy);
    }
}
