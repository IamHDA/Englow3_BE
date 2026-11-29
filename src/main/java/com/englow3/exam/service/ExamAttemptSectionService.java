package com.englow3.exam.service;

import java.util.UUID;

import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.result.ExamAttemptResult;
import com.englow3.exam.entity.SectionType;

/** The sections of an attempt over a paper with a submission window: opened, handed in or skipped one at a time. */
public interface ExamAttemptSectionService {

    /** Starts the section's own clock; a section opens once. */
    ExamAttemptResult openSection(UUID attemptId, SectionType sectionType);

    /**
     * Hands in the section's answers and marks them, which scores the attempt when every required section is in. A
     * Writing or Speaking section is sent to grading instead and awaits its marks, which leaves the attempt awaiting
     * grades once every section is in. A Speaking answer is a question listed in the answers: its recording is sealed
     * first.
     *
     * @param command
     *            the answers of this section only
     */
    ExamAttemptResult submitSection(SubmitExamAttemptCommand command, SectionType sectionType);

    /** Leaves out a section the paper allows leaving out. */
    ExamAttemptResult skipSection(UUID attemptId, SectionType sectionType);

    /**
     * Takes in the marks {@code grading} has for an answer after announcing them: records them on the answer, scores
     * its section once every answer of it is marked, and settles the attempt. A correction after the attempt is scored
     * recomputes the section and the overall band. Hearing the same result again, or one that is not in yet, changes
     * nothing; an answer that is no attempt's is ignored. Runs in a transaction of its own, for a listener that runs
     * after the announcing one has committed.
     */
    void markAnswer(UUID answerId);

    /**
     * Takes in the marks {@code grading} has for the attempt's answers that still await them, for when an announcement
     * was lost: those are not durable. Safe to repeat.
     */
    void reconcileMarks(UUID attemptId);

    /**
     * Brings an attempt over a submission window up to date with the clock, with no learner acting. A section open past
     * its own clock is handed in from the last saved draft, with its recordings sealed first, as the learner's hand-in
     * would, and dated at the moment the clock ran out. The marks {@code grading} already holds are then taken in and
     * the attempt is settled, which expires it once the deadline or the grading window has passed. A listed recording
     * that cannot be sealed leaves its question unanswered. Safe to repeat: an attempt with nothing due is unchanged.
     */
    void sweep(UUID attemptId);
}
