package com.englow3.flashcard.dto.result;

import java.time.Instant;
import java.util.UUID;

import com.englow3.flashcard.entity.Flashcard;
import com.englow3.flashcard.entity.FlashcardReview;
import com.englow3.flashcard.entity.FlashcardReviewStatus;

public record FlashcardResult(UUID id, int orderNo, String lemma, String partOfSpeech, String senseLabel, String ipaUs,
        String ipaUk, String audioUsUrl, String audioUkUrl, String definitionEn, String definitionVi,
        String exampleSentence, String exampleTranslationVi, String mnemonicTipVi, String cefrLevel,
        FlashcardReviewStatus status, Instant dueAt, int lapseCount) {

    public static FlashcardResult of(Flashcard card, FlashcardReview review, String audioUsUrl, String audioUkUrl) {
        return new FlashcardResult(card.getId(), card.getOrderNo(), card.getLemma(), card.getPartOfSpeech(),
                card.getSenseLabel(), card.getIpaUs(), card.getIpaUk(), audioUsUrl, audioUkUrl, card.getDefinitionEn(),
                card.getDefinitionVi(), card.getExampleSentence(), card.getExampleTranslationVi(),
                card.getMnemonicTipVi(), card.getCefrLevel(),
                review == null ? FlashcardReviewStatus.NEW : review.getStatus(),
                review == null ? null : review.getDueAt(), review == null ? 0 : review.getLapseCount());
    }
}
