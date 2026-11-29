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
}
