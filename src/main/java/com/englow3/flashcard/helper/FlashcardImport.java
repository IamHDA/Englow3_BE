package com.englow3.flashcard.helper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.englow3.flashcard.dto.command.AddFlashcardsCommand.NewCard;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.storage.PipelineObjectKey;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public final class FlashcardImport {

    static final int MAX_CARDS = 5_000;

    private FlashcardImport() {
    }

    public record Rejection(int index, String lemma, String reason) {
    }

    public record Report(List<NewCard> cards, List<Rejection> rejections) {

        public int acceptedCount() {
            return cards.size();
        }

        public int rejectedCount() {
            return rejections.size();
        }

        public boolean isEmpty() {
            return cards.isEmpty();
        }
    }

    public static Report read(ObjectMapper objectMapper, String json) {
        // ------------- [1]. A list of cards within the size limit -------------
        JsonNode root = cardsOf(parse(objectMapper, json));
        if (root == null) {
            throw new BadRequestException("FLASHCARD_IMPORT_NOT_A_LIST",
                    "The file must be a flashcard batch, or a JSON array of cards");
        }
        if (root.size() > MAX_CARDS) {
            throw new BadRequestException("FLASHCARD_IMPORT_TOO_LARGE",
                    "A file may hold at most %d cards; this one has %d".formatted(MAX_CARDS, root.size()));
        }

        // ------------- [2]. Each row becomes a card or a rejection with its reason; repeats are rejected -------------
        List<NewCard> cards = new ArrayList<>();
        List<Rejection> rejections = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for (int i = 0; i < root.size(); i++) {
            JsonNode row = root.get(i);
            String lemma = text(row, "lemma");
            String reason = rejectionFor(row, lemma, seen);

            if (reason != null) {
                rejections.add(new Rejection(i + 1, lemma == null ? "" : lemma, reason));
                continue;
            }
            seen.add(key(row, lemma));
            cards.add(cardFrom(row, lemma));
        }

        return new Report(List.copyOf(cards), List.copyOf(rejections));
    }

    private static JsonNode cardsOf(JsonNode root) {
        if (root.isArray()) {
            return root;
        }
        JsonNode cards = root.path("flashcards");
        return cards.isArray() ? cards : null;
    }

    private static String rejectionFor(JsonNode row, String lemma, Set<String> seen) {
        if (!row.isObject()) {
            return "Not a card object";
        }
        if (lemma == null) {
            return "No lemma";
        }
        if (definition(row, "en") == null) {
            return "No English definition";
        }
        if (text(row, "pos") == null) {
            return "No part of speech";
        }
        if (text(row, "ipa_us") == null) {
            return "No US pronunciation";
        }
        if (definition(row, "vi") == null) {
            return "No Vietnamese definition";
        }
        if (example(row, "sentence") == null) {
            return "No example sentence";
        }
        if (text(row, "sense_label_en") == null) {
            return "No sense label";
        }
        if (seen.contains(key(row, lemma))) {
            return "Already in this file";
        }
        return null;
    }

    private static NewCard cardFrom(JsonNode row, String lemma) {
        return new NewCard(lemma, text(row, "pos"), text(row, "sense_label_en"), text(row, "ipa_us"),
                text(row, "ipa_uk"), PipelineObjectKey.objectKey(text(row, "audio_url_us")),
                PipelineObjectKey.objectKey(text(row, "audio_url_uk")), definition(row, "en"), definition(row, "vi"),
                example(row, "sentence"), example(row, "translation"), text(row, "mnemonic_tip_vi"),
                text(row, "cefr_level"));
    }

    private static String definition(JsonNode row, String side) {
        return text(row.path("definition"), side);
    }

    private static String example(JsonNode row, String side) {
        JsonNode examples = row.path("examples");
        return examples.isArray() && !examples.isEmpty() ? text(examples.get(0), side) : null;
    }

    private static String key(JsonNode row, String lemma) {
        return String.join("|", lemma.strip().toLowerCase(Locale.ROOT), normalised(text(row, "pos")),
                String.valueOf(row.path("sense_index").asInt(1)), normalised(text(row, "sense_label_en")));
    }

    private static String normalised(String value) {
        return value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
    }

    private static String text(JsonNode row, String field) {
        return blankToNull(row.path(field).asString(null));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static JsonNode parse(ObjectMapper objectMapper, String json) {
        try {
            return objectMapper.readTree(json);
        } catch (JacksonException malformed) {
            throw new BadRequestException("FLASHCARD_IMPORT_UNREADABLE", "The file is not valid JSON");
        }
    }
}
