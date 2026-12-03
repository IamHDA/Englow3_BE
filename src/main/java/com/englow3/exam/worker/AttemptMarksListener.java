package com.englow3.exam.worker;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import com.englow3.exam.service.ExamAttemptSectionService;
import com.englow3.grading.api.AnswerGraded;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Takes the marks of a Writing or Speaking answer into its attempt once grading has committed them, so a section and an
 * attempt are scored without the learner opening them.
 * <p>
 * The announcement is not durable, and the grading itself is saved and must not be reported as failed because the
 * attempt could not keep up: a failure is logged and left to {@link ExamAttemptSectionService#reconcileMarks}.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AttemptMarksListener {

    private final ExamAttemptSectionService sections;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAnswerGraded(AnswerGraded event) {
        try {
            sections.markAnswer(event.answerId());
        } catch (RuntimeException failure) {
            log.warn("Marks of answer {} not taken in yet: {}", event.answerId(), failure.toString());
        }
    }
}
