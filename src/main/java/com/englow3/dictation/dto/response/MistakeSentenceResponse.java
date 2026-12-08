package com.englow3.dictation.dto.response;

import java.util.UUID;

import com.englow3.dictation.dto.result.MistakeSentenceResult;
import io.swagger.v3.oas.annotations.media.Schema;

public record MistakeSentenceResponse(UUID sentenceId, String audioUrl, int audioDurationSeconds,
        @Schema(nullable = true) Integer audioStartMs, @Schema(nullable = true) Integer audioEndMs, UUID lessonId,
        String lessonTitle, int bestAccuracyPercent, long attemptCount, @Schema(nullable = true) String lastResponse) {

    public static MistakeSentenceResponse from(MistakeSentenceResult sentence) {
        return new MistakeSentenceResponse(sentence.sentenceId(), sentence.audioUrl(), sentence.audioDurationSeconds(),
                sentence.audioStartMs(), sentence.audioEndMs(), sentence.lessonId(), sentence.lessonTitle(),
                sentence.bestAccuracyPercent(), sentence.attemptCount(), sentence.lastResponse());
    }
}
