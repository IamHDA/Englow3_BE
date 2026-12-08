package com.englow3.exam.worker;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.exam.service.ExamAttemptSettlementService;
import com.englow3.grading.api.AnswerGraded;

class AttemptGradesListenerTest {

    private final ExamAttemptSettlementService sections = mock(ExamAttemptSettlementService.class);
    private final AttemptGradesListener listener = new AttemptGradesListener(sections);

    @Test
    void takesInTheMarksOfTheAnswerThatWasGraded() {
        UUID answerId = UUID.randomUUID();

        listener.onAnswerGraded(new AnswerGraded(answerId));

        verify(sections).gradeAnswer(answerId);
    }

    @Test
    void aFailureIsNotRaisedToTheGradingThatAnnouncedTheResult() {
        UUID answerId = UUID.randomUUID();
        doThrow(new IllegalStateException("attempt busy")).when(sections).gradeAnswer(answerId);

        assertThatCode(() -> listener.onAnswerGraded(new AnswerGraded(answerId))).doesNotThrowAnyException();
    }
}
