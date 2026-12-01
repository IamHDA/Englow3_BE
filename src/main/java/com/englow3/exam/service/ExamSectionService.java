package com.englow3.exam.service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.englow3.exam.dto.result.SectionSittingResult;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;

public interface ExamSectionService {
    void initialize(UUID attemptId);

    SectionSittingResult inspect(UUID attemptId);

    SectionSittingResult open(UUID attemptId, String type);

    SectionSittingResult save(UUID attemptId, String type, long revision, List<SubmittedAnswer> answers);

    SectionSittingResult submit(UUID attemptId, String type, List<SubmittedAnswer> answers);

    SectionSittingResult skip(UUID attemptId, String type);

    void reconcileAnswer(UUID answerId);

    void synchronize(UUID attemptId);
}
