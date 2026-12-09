package com.englow3.flashcard.entity;

import java.util.UUID;

import com.englow3.flashcard.dto.command.PersonalCardCommand;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "flashcards")
@Getter
public class Flashcard {

    @Id
    private UUID id;

    @Column(name = "flashcard_set_id", nullable = false, updatable = false)
    private UUID flashcardSetId;

    @Column(name = "order_no", nullable = false)
    private int orderNo;

    @Column(nullable = false)
    private String lemma;

    @Column(name = "part_of_speech", nullable = false)
    private String partOfSpeech;

    @Column(name = "sense_label", nullable = false)
    private String senseLabel;

    @Column(name = "ipa_us", nullable = false)
    private String ipaUs;

    @Column(name = "ipa_uk")
    private String ipaUk;

    @Column(name = "audio_us_object_key")
    private String audioUsObjectKey;

    @Column(name = "audio_uk_object_key")
    private String audioUkObjectKey;

    @Column(name = "definition_en", nullable = false)
    private String definitionEn;

    @Column(name = "definition_vi", nullable = false)
    private String definitionVi;

    @Column(name = "example_sentence", nullable = false)
    private String exampleSentence;

    @Column(name = "example_translation_vi")
    private String exampleTranslationVi;

    @Column(name = "mnemonic_tip_vi")
    private String mnemonicTipVi;

    @Column(name = "cefr_level")
    private String cefrLevel;

    protected Flashcard() {
    }

    public static Flashcard of(UUID flashcardSetId, int orderNo, String lemma, String partOfSpeech, String senseLabel,
            String ipaUs, String ipaUk, String audioUsObjectKey, String audioUkObjectKey, String definitionEn,
            String definitionVi, String exampleSentence, String exampleTranslationVi, String mnemonicTipVi,
            String cefrLevel) {
        Flashcard card = new Flashcard();
        card.id = UUID.randomUUID();
        card.flashcardSetId = flashcardSetId;
        card.orderNo = orderNo;
        card.lemma = lemma;
        card.partOfSpeech = partOfSpeech;
        card.senseLabel = senseLabel;
        card.ipaUs = ipaUs;
        card.ipaUk = ipaUk;
        card.audioUsObjectKey = audioUsObjectKey;
        card.audioUkObjectKey = audioUkObjectKey;
        card.definitionEn = definitionEn;
        card.definitionVi = definitionVi;
        card.exampleSentence = exampleSentence;
        card.exampleTranslationVi = exampleTranslationVi;
        card.mnemonicTipVi = mnemonicTipVi;
        card.cefrLevel = cefrLevel;
        return card;
    }

    public static Flashcard personal(UUID flashcardSetId, int orderNo, PersonalCardCommand content) {
        Flashcard card = new Flashcard();
        card.id = UUID.randomUUID();
        card.flashcardSetId = flashcardSetId;
        card.orderNo = orderNo;
        card.apply(content);
        return card;
    }

    public void revise(PersonalCardCommand content) {
        apply(content);
    }

    private void apply(PersonalCardCommand content) {
        this.lemma = content.lemma();
        this.definitionVi = content.definitionVi();
        this.partOfSpeech = content.partOfSpeech();
        this.ipaUs = content.ipaUs();
        this.definitionEn = content.definitionEn();
        this.exampleSentence = content.exampleSentence();
        this.exampleTranslationVi = content.exampleTranslationVi();
        this.mnemonicTipVi = content.mnemonicTipVi();
    }
}
