package com.englow3.exam.dto.result;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.entity.AnswerGradingStatus;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.ExamAttemptMode;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.SectionType;

/**
 * Where a learner is in an attempt: the clock and state of every section, the saved draft, and what has been handed in
 * and marked so far.
 *
 * @param sectioned
 *            whether the attempt is handed in section by section; a single sitting has no sections to open until it is
 *            scored
 * @param mode
 *            FULL for the test as sat, PRACTICE for a practice of chosen parts
 * @param timeLimitSeconds
 *            the clock the attempt was started with; null for an untimed practice, whose sections show no countdown
 * @param gradingDeadlineAt
 *            after this, marks that never came no longer hold the attempt; null for a single sitting
 * @param draftVersion
 *            the revision the next draft save must name
 * @param draftAnswers
 *            the draft of every section, as last saved
 * @param overallBand
 *            the attempt's converted score, null until it has one
 * @param estimated
 *            true while the attempt may still be scored, so a missing band is not final
 */
public record SectionSittingResult(UUID attemptId, UUID examId, String title, ExamAttemptStatus status,
        boolean sectioned, ExamAttemptMode mode, Integer timeLimitSeconds, Instant deadlineAt,
        Instant gradingDeadlineAt, long draftVersion, List<SubmittedAnswer> draftAnswers, List<SectionState> sections,
        List<AnswerResult> answers, BigDecimal overallBand, boolean estimated) {

    /**
     * @param id
     *            the paper's section the learner is sitting
     * @param band
     *            the section's band, null where none applies
     */
    public record SectionState(UUID id, SectionType type, AttemptSectionStatus status, Instant startedAt,
            Instant expiresAt, Instant submittedAt, BigDecimal rawScore, BigDecimal maxRawScore, BigDecimal band,
            int questionCount) {
    }

    /**
     * @param audioUrl
     *            a short-lived link to the learner's own recording; null on any other answer
     * @param report
     *            {@code grading}'s JSON report once the answer is marked, else null
     * @param rawScore
     *            the points awarded, 0 while the answer awaits its marks
     */
    public record AnswerResult(UUID questionId, AnswerGradingStatus gradingStatus, String textAnswer, String audioUrl,
            String report, BigDecimal rawScore) {
    }
}
