package com.englow3.exam.worker;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;

import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.service.ExamAttemptSectionService;

class ExamAttemptSweeperTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-29T10:00:00Z"), ZoneOffset.UTC);

    private final ExamAttemptSectionService sections = mock(ExamAttemptSectionService.class);
    private final ExamAttemptRepository attemptRepo = mock(ExamAttemptRepository.class);
    private final ExamAttemptSweeper sweeper = new ExamAttemptSweeper(sections, attemptRepo, CLOCK);

    @Test
    void sweepsTheAttemptsWithSomethingDueThenTheOnesWaitingOnMarksInPagesOfFifty() {
        UUID due = UUID.randomUUID(), waiting = UUID.randomUUID();
        when(attemptRepo.findIdsDueForSweep(CLOCK.instant(), PageRequest.of(0, 50))).thenReturn(List.of(due));
        when(attemptRepo.findIdsAwaitingGrades(PageRequest.of(0, 50))).thenReturn(List.of(waiting));

        sweeper.sweep();

        var order = inOrder(sections);
        order.verify(sections).sweep(due);
        order.verify(sections).sweep(waiting);
    }

    @Test
    void oneFailingAttemptDoesNotStopTheRest() {
        UUID failing = UUID.randomUUID(), next = UUID.randomUUID(), waiting = UUID.randomUUID();
        when(attemptRepo.findIdsDueForSweep(eq(CLOCK.instant()), any())).thenReturn(List.of(failing, next));
        when(attemptRepo.findIdsAwaitingGrades(any())).thenReturn(List.of(waiting));
        doThrow(new IllegalStateException("storage unavailable")).when(sections).sweep(failing);

        assertThatCode(sweeper::sweep).doesNotThrowAnyException();

        verify(sections).sweep(next);
        verify(sections).sweep(waiting);
    }

    @Test
    void doesNothingWhenNothingIsDue() {
        when(attemptRepo.findIdsDueForSweep(eq(CLOCK.instant()), any())).thenReturn(List.of());
        when(attemptRepo.findIdsAwaitingGrades(any())).thenReturn(List.of());

        sweeper.sweep();

        org.mockito.Mockito.verifyNoInteractions(sections);
    }
}
