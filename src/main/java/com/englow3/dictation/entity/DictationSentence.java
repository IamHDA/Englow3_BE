package com.englow3.dictation.entity;

import java.util.UUID;

import com.englow3.shared.error.BadRequestException;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "dictation_sentences")
@Getter
public class DictationSentence {

    @Id
    private UUID id;

    @Column(name = "dictation_lesson_id", nullable = false, updatable = false)
    private UUID dictationLessonId;

    @Column(name = "order_no", nullable = false)
    private int orderNo;

    @Column(nullable = false)
    private String text;

    @Column(name = "translation_vi")
    private String translationVi;

    @Column(name = "audio_object_key", nullable = false)
    private String audioObjectKey;

    @Column(name = "audio_duration_seconds", nullable = false)
    private int audioDurationSeconds;

    @Column(name = "hint_word_count", nullable = false)
    private int hintWordCount;

    @Column(name = "hint_first_letters")
    private String hintFirstLetters;

    @Column(name = "hint_reveal_word")
    private String hintRevealWord;

    @Column(name = "hint_partial_transcript")
    private String hintPartialTranscript;

    @Column(name = "audio_start_ms")
    private Integer audioStartMs;

    @Column(name = "audio_end_ms")
    private Integer audioEndMs;

    protected DictationSentence() {
    }

    public static DictationSentence of(UUID lessonId, int orderNo, String text, String translationVi,
            String audioObjectKey, int audioDurationSeconds, int hintWordCount, String firstLetters, String revealWord,
            String partialTranscript) {
        return of(lessonId, orderNo, text, translationVi, audioObjectKey, audioDurationSeconds, hintWordCount,
                firstLetters, revealWord, partialTranscript, null, null);
    }

    public static DictationSentence of(UUID lessonId, int orderNo, String text, String translationVi,
            String audioObjectKey, int audioDurationSeconds, int hintWordCount, String firstLetters, String revealWord,
            String partialTranscript, Integer audioStartMs, Integer audioEndMs) {
        // ------------- [1]. The audio window, if any, must be valid -------------
        requireWindow(audioStartMs, audioEndMs);

        // ------------- [2]. Build the sentence -------------
        DictationSentence sentence = new DictationSentence();
        sentence.id = UUID.randomUUID();
        sentence.dictationLessonId = lessonId;
        sentence.orderNo = orderNo;
        sentence.text = text;
        sentence.translationVi = translationVi;
        sentence.audioObjectKey = audioObjectKey;
        sentence.audioDurationSeconds = audioDurationSeconds;
        sentence.hintWordCount = hintWordCount;
        sentence.hintFirstLetters = firstLetters;
        sentence.hintRevealWord = revealWord;
        sentence.hintPartialTranscript = partialTranscript;
        sentence.audioStartMs = audioStartMs;
        sentence.audioEndMs = audioEndMs;
        return sentence;
    }

    private static void requireWindow(Integer startMs, Integer endMs) {
        if (startMs == null && endMs == null) {
            return;
        }
        if (startMs == null || endMs == null || startMs < 0 || endMs <= startMs) {
            throw new BadRequestException("DICTATION_AUDIO_WINDOW_INVALID",
                    "A sentence's audio window needs a start and a later end");
        }
    }
}
