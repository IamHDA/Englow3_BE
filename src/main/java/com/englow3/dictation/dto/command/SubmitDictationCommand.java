package com.englow3.dictation.dto.command;

import java.util.UUID;

public record SubmitDictationCommand(UUID sentenceId, String response, UUID submissionId) {

    public SubmitDictationCommand(UUID sentenceId, String response) {
        this(sentenceId, response, null);
    }
}
