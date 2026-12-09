package com.englow3.exam.worker;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import com.englow3.exam.service.ExamAttemptSettlementService;
import com.englow3.grading.api.AnswerGraded;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@RequiredArgsConstructor
@Slf4j
public class AttemptGradesListener {

    private final ExamAttemptSettlementService sections;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAnswerGraded(AnswerGraded event) {
        try {
            sections.gradeAnswer(event.answerId());
        } catch (RuntimeException failure) {
            log.warn("Grades of answer {} not taken in yet: {}", event.answerId(), failure.toString());
        }
    }
}
