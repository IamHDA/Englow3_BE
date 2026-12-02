package com.englow3.exam.dto.request;

import java.util.List;
import java.util.UUID;

import com.englow3.exam.dto.command.SubmitExamAttemptCommand;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SubmitExamAttemptRequest(@NotNull @Size(max = 500) List<@NotNull @Valid AnswerRequest> answers) {

    /**
     * @param selectedOptionIds
     *            the chosen options; empty on a TEXT_ENTRY question
     * @param textAnswer
     *            what the learner typed on a TEXT_ENTRY question or wrote on a WRITTEN_RESPONSE one; absent otherwise
     * @param audioUploadId
     *            on a SPOKEN_RESPONSE question, the question's own id once its recording is uploaded; absent otherwise
     */
    public record AnswerRequest(@NotNull UUID questionId,
            @NotNull @Size(max = 20) List<@NotNull UUID> selectedOptionIds, @Size(max = 30000) String textAnswer,
            UUID audioUploadId) {
    }

    public SubmitExamAttemptCommand toCommand(UUID attemptId) {
        return new SubmitExamAttemptCommand(attemptId,
                answers.stream().map(answer -> new SubmitExamAttemptCommand.SubmittedAnswer(answer.questionId(),
                        answer.selectedOptionIds(), answer.textAnswer(), answer.audioUploadId())).toList());
    }
}
