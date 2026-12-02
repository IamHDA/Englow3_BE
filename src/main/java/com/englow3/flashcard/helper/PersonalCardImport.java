package com.englow3.flashcard.helper;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.englow3.flashcard.dto.command.PersonalCardCommand;
import com.englow3.flashcard.dto.command.PersonalCardDuplicatePolicy;
import com.englow3.flashcard.entity.Flashcard;

/** Exact pair matching for personal card imports; content itself is never rewritten by normalization. */
public final class PersonalCardImport {

    private PersonalCardImport() {
    }

    public static List<PersonalCardCommand> accepted(List<PersonalCardCommand> incoming,
            PersonalCardDuplicatePolicy policy, List<Flashcard> existing) {
        if (policy == PersonalCardDuplicatePolicy.KEEP) {
            return List.copyOf(incoming);
        }

        Set<Pair> known = new HashSet<>();
        existing.forEach(card -> known.add(pair(card.getLemma(), card.getDefinitionVi())));
        List<PersonalCardCommand> accepted = new ArrayList<>(incoming.size());
        for (PersonalCardCommand card : incoming) {
            if (known.add(pair(card.lemma(), card.definitionVi()))) {
                accepted.add(card);
            }
        }
        return List.copyOf(accepted);
    }

    private static Pair pair(String lemma, String definitionVi) {
        return new Pair(canonical(lemma), canonical(definitionVi));
    }

    private static String canonical(String text) {
        String lineEnds = Normalizer.normalize(text.replace("\r\n", "\n").replace('\r', '\n'), Normalizer.Form.NFC);
        int start = 0;
        while (start < lineEnds.length()) {
            int codePoint = lineEnds.codePointAt(start);
            if (!isEcmaWhitespace(codePoint)) {
                break;
            }
            start += Character.charCount(codePoint);
        }
        int end = lineEnds.length();
        while (end > start) {
            int codePoint = lineEnds.codePointBefore(end);
            if (!isEcmaWhitespace(codePoint)) {
                break;
            }
            end -= Character.charCount(codePoint);
        }
        return lineEnds.substring(start, end);
    }

    /** ECMAScript String.trim whitespace, including NBSP and BOM, to keep browser previews in agreement. */
    private static boolean isEcmaWhitespace(int codePoint) {
        return codePoint == 0x0009 || codePoint == 0x000A || codePoint == 0x000B || codePoint == 0x000C
                || codePoint == 0x000D || codePoint == 0xFEFF || codePoint == 0x2028 || codePoint == 0x2029
                || Character.getType(codePoint) == Character.SPACE_SEPARATOR;
    }

    private record Pair(String lemma, String definitionVi) {
    }
}
