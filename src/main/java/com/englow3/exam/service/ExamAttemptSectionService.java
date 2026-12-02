package com.englow3.exam.service;

import java.util.UUID;

import com.englow3.exam.dto.command.SaveExamDraftCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.result.SectionSittingResult;
import com.englow3.exam.entity.SectionType;

/**
 * The sections of an attempt over a paper with a submission window: opened, handed in or skipped one at a time. Every
 * call by the learner answers with the whole sitting as {@link SectionSittingResult}.
 */
public interface ExamAttemptSectionService {

    /**
     * Where the caller's own attempt stands. Strictly a read: no lock, no hand-in of a section whose clock ran out, no
     * settling, no request to grading - the sweep does those. An attempt that is not sectioned answers with what it
     * has.
     */
    SectionSittingResult inspect(UUID attemptId);

    /**
     * Saves the answers of one open section on its clock, replacing that section's earlier draft and leaving every
     * other section's untouched. The draft is what the sweep hands in when the clock runs out.
     *
     * @param command
     *            the draft revision the caller last saw, and the answers of this section only
     *
     * @throws com.englow3.shared.error.ConflictException
     *             SECTION_NOT_OPEN, SECTION_EXPIRED, or EXAM_DRAFT_CHANGED when the revision is not the stored one
     */
    SectionSittingResult saveDraft(SaveExamDraftCommand command, SectionType sectionType);

    /**
     * Starts the section's own clock; a section opens once. A Writing or Speaking section is not opened when the
     * learner's remaining daily AI allowance is smaller than the productive questions the attempt covers in it (marking
     * them spends it); nothing changes then.
     *
     * @throws com.englow3.shared.error.ConflictException
     *             GRADING_DAILY_LIMIT_REACHED when the allowance cannot cover the section's answers
     */
    SectionSittingResult openSection(UUID attemptId, SectionType sectionType);

    /**
     * Hands in the section's answers and marks them, which scores the attempt when every required section is in. A
     * Writing or Speaking section is sent to grading instead and awaits its marks, which leaves the attempt awaiting
     * grades once every section is in. A Speaking answer is a question listed in the answers: its recording is sealed
     * first (a no-op when the learner already sealed it). The hand-in is never refused for the daily AI allowance: an
     * answer that finds it spent goes to the teacher queue. Handing in a section already submitted or skipped is a
     * retry: it returns the current sitting and changes nothing.
     *
     * @param command
     *            the answers of this section only
     */
    SectionSittingResult submitSection(SubmitExamAttemptCommand command, SectionType sectionType);

    /** Leaves out a section the paper allows leaving out. */
    SectionSittingResult skipSection(UUID attemptId, SectionType sectionType);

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
     * that cannot be sealed leaves its question unanswered. Like the learner's hand-in, never refused for the daily AI
     * allowance. Safe to repeat: an attempt with nothing due is unchanged.
     */
    void sweep(UUID attemptId);
}
