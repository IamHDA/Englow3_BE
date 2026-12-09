package com.englow3.dictation.dto.result;

import java.math.BigDecimal;
import java.util.UUID;

public record DictationSubmissionResult(UUID sentenceId, String correctText, String translationVi, String response,
        BigDecimal accuracyPercent, int correctWordCount, int totalWordCount, boolean cleared) {
}
