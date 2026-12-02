package com.englow3.grading.service;

import java.util.UUID;

import com.englow3.grading.dto.command.AssignReviewerCommand;
import com.englow3.grading.dto.command.CorrectGradingCommand;
import com.englow3.grading.dto.command.MarkGradingCommand;

public interface AnswerGradingService {

    /**
     * The AI's result for a grading. Safe to repeat, and ignored when the grading is no longer waiting for the AI.
     * Publishes {@code AnswerGraded} when it is recorded.
     */
    void recordResult(UUID gradingId, String report, String transcript);

    /**
     * The AI gave up on a grading, so it goes to a person. Safe to repeat, and ignored when the grading is no longer
     * waiting for the AI.
     */
    void fail(UUID gradingId);

    /**
     * An administrator's correction of the latest, completed grading of an answer. Who may do this is for the caller to
     * decide. Publishes {@code AnswerGraded}.
     *
     * @return the id of the new grading, the answer's latest revision
     */
    UUID correct(CorrectGradingCommand command);

    /**
     * Hands the latest grading of an answer to a person when the AI has not answered it or gave up on it. Who may ask
     * is for the caller to decide.
     */
    void sendToReview(UUID answerId);

    /**
     * Hands a grading waiting for a person to a staff member or administrator: an administrator to anyone, staff only
     * to themselves and only a grading they may see in the queue. Refused when the grading moved on (revision or
     * status), or when it is not held by who the caller expected. An earlier assignment ends and stays as history;
     * assigning it to who already holds it changes nothing.
     */
    void assignReviewer(AssignReviewerCommand command);

    /**
     * A person's marking of a grading waiting for one. The assigned reviewer may mark it; when nobody is assigned, the
     * prompt's author may; an administrator may mark any. Nobody marks their own answer. Ends the assignment and
     * publishes {@code AnswerGraded}.
     */
    void markByReviewer(MarkGradingCommand command);
}
