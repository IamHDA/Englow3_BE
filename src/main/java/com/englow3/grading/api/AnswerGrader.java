package com.englow3.grading.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Marking of Writing and Speaking answers, for the exam module. Exam owns the answer and the prompt; grading owns the
 * marking, and reads nothing of exam's, so everything it needs to mark arrives in the request. Plain values only.
 */
public interface AnswerGrader {

    /**
     * Asks for the answer to be marked. Asking again for an answer that already has a grading changes nothing, so a
     * caller can repeat the request after a failure without marking twice. Grading publishes {@link AnswerGraded} when
     * the result is in. The AI marks it whenever automatic marking is on for the skill, outside the learner's daily AI
     * allowance; otherwise a person does.
     */
    void request(Request request);

    /**
     * The latest grading of each answer, one call for the whole set. An answer that was never requested is absent.
     * Events are not durable, so a caller that missed {@link AnswerGraded} finds the result here.
     */
    List<Grading> current(Collection<UUID> answerIds);

    /**
     * @param answerId
     *            the caller's own reference to the answer
     * @param submittedBy
     *            the learner who wrote or recorded it; nobody may grade their own answer
     * @param promptAuthorId
     *            who wrote the prompt, the default reviewer while nobody is assigned; null when unknown
     * @param skill
     *            WRITING or SPEAKING
     * @param promptSnapshot
     *            the prompt and its rubric notes as a JSON object, as the learner saw them
     * @param answerText
     *            the learner's text for WRITING, null for SPEAKING
     * @param audioObjectKey
     *            the recording for SPEAKING, null for WRITING
     */
    record Request(UUID answerId, UUID submittedBy, UUID promptAuthorId, String skill, String promptSnapshot,
            String answerText, String audioObjectKey) {
    }

    /**
     * @param revision
     *            1 for the first marking, one more for each correction
     * @param status
     *            QUEUED, NEEDS_REVIEW, COMPLETED or FAILED
     * @param overall
     *            mean of the four criteria on the 0-9 scale, in half bands; an estimated practice score. Null until
     *            COMPLETED
     * @param report
     *            JSON object with {@code criteria} (key, score, feedback), {@code summary}, {@code strengths} and
     *            {@code improvements}. Null until COMPLETED
     * @param transcript
     *            what was said, for SPEAKING; may be null
     * @param gradedAt
     *            when the result was recorded; null until COMPLETED
     */
    record Grading(UUID answerId, int revision, String status, BigDecimal overall, String report, String transcript,
            Instant gradedAt) {
    }
}
