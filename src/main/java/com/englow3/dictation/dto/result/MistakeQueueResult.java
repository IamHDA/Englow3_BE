package com.englow3.dictation.dto.result;

import java.util.List;

public record MistakeQueueResult(List<MistakeSentenceResult> sentences) {
}
