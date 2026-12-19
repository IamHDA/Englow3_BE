package com.englow3.dictation.dto.result;

import java.math.BigDecimal;
import java.util.UUID;

public record DictationSentenceResult(UUID id, int orderNo, String text, String translationVi, String audioUrl,
        int audioDurationSeconds, int hintWordCount, String hintFirstLetters, String hintRevealWord,
        String hintPartialTranscript, Integer audioStartMs, Integer audioEndMs, BigDecimal bestAccuracyPercent) {
}
