package com.englow3.dictation.dto.request;

import java.util.List;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record SaveAuthoringRequest(@PositiveOrZero Long version, @NotNull @Valid CreateDictationLessonRequest metadata,
        @NotNull @Size(max = 200) List<@NotNull @Valid SentenceRequest> sentences) {
    public record SentenceRequest(@NotBlank @Size(max = 1000) String text, @Size(max = 1000) String translationVi,
            @NotBlank @Size(max = 500) String audioObjectKey, @Positive int audioDurationSeconds,
            String hintFirstLetters, String hintRevealWord, String hintPartialTranscript, Integer audioStartMs,
            Integer audioEndMs) {
    }
}
