package com.englow3.exam.worker;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import com.englow3.grading.api.AnswerGraded;
import com.englow3.exam.service.ExamSectionService;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class ExamGradingListener {
    private final ExamSectionService service;

    @TransactionalEventListener
    public void graded(AnswerGraded event) {
        service.reconcileAnswer(event.answerId());
    }
}
