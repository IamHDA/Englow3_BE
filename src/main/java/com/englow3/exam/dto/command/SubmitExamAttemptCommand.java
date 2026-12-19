package com.englow3.exam.dto.command;

import java.util.List;
import java.util.UUID;

public record SubmitExamAttemptCommand(UUID attemptId, List<SubmittedAnswer> answers) {

    public record SubmittedAnswer(UUID questionId, List<UUID> selectedOptionIds, String textAnswer,
            UUID audioUploadId) {

        public SubmittedAnswer {
            selectedOptionIds = selectedOptionIds == null ? List.of() : List.copyOf(selectedOptionIds);
        }

        public SubmittedAnswer(UUID questionId, List<UUID> selectedOptionIds, String textAnswer) {
            this(questionId, selectedOptionIds, textAnswer, null);
        }

        public SubmittedAnswer(UUID questionId, List<UUID> selectedOptionIds) {
            this(questionId, selectedOptionIds, null, null);
        }
    }
}
