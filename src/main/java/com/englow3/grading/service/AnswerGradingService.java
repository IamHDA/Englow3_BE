package com.englow3.grading.service;

import java.util.UUID;

import com.englow3.grading.dto.command.CorrectGradingCommand;

public interface AnswerGradingService {

    /**
     * The AI's result for a grading. Safe to repeat, and ignored when the grading is no longer waiting for the AI.
     * Publishes {@code AnswerGraded} when it is recorded.
     */
    void recordResult(UUID gradingId, String report, String transcript);

    /**
     * The AI gave up on a grading. Safe to repeat, and ignored when the grading is no longer waiting for the AI.
     */
    void fail(UUID gradingId, String code);

    /**
     * An administrator's correction of the latest, completed grading of an answer. Who may do this is for the caller to
     * decide. Publishes {@code AnswerGraded}.
     */
    void correct(CorrectGradingCommand command);
}
