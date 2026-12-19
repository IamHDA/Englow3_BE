package com.englow3.flashcard.helper;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.englow3.flashcard.dto.command.PersonalCardCommand;
import com.englow3.flashcard.dto.command.PersonalCardDuplicatePolicy;
import com.englow3.flashcard.entity.Flashcard;

class PersonalCardImportTest {

    @Test
    void skipExactUsesNfcTrimAndCanonicalLineEndsOnly() {
        Flashcard existing = card(1, "café", "two\nlines");
        PersonalCardCommand normalizedPair = card("\uFEFFcafe\u0301\u00A0", "\u00A0\uFEFFtwo\r\nlines\u00A0");
        PersonalCardCommand caseChanged = card("Café", "two\nlines");
        PersonalCardCommand meaningChanged = card("café", "two different lines");

        List<PersonalCardCommand> accepted = PersonalCardImport.accepted(
                List.of(normalizedPair, caseChanged, meaningChanged), PersonalCardDuplicatePolicy.SKIP_EXACT,
                List.of(existing));

        assertThat(accepted).containsExactly(caseChanged, meaningChanged);
        assertThat(normalizedPair.lemma()).isEqualTo("\uFEFFcafe\u0301\u00A0");
    }

    @Test
    void keepRetainsExistingAndRequestDuplicates() {
        Flashcard existing = card(1, "ticket", "vé");
        PersonalCardCommand incoming = card("ticket", "vé");

        assertThat(PersonalCardImport.accepted(List.of(incoming, incoming), PersonalCardDuplicatePolicy.KEEP,
                List.of(existing))).containsExactly(incoming, incoming);
    }

    private static Flashcard card(int order, String lemma, String definitionVi) {
        return Flashcard.personal(java.util.UUID.randomUUID(), order,
                new PersonalCardCommand(lemma, definitionVi, null, null, null, null, null, null));
    }

    private static PersonalCardCommand card(String lemma, String definitionVi) {
        return new PersonalCardCommand(lemma, definitionVi, null, null, null, null, null, null);
    }
}
