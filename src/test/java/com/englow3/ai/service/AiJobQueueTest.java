package com.englow3.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import com.englow3.ai.entity.AiJob;
import com.englow3.ai.entity.AiJobType;
import com.englow3.ai.repository.AiJobRepository;
import com.englow3.ai.service.impl.AiJobQueueImpl;
import com.englow3.shared.time.StudyCalendar;
import com.englow3.subscription.api.PlanEntitlements;

class AiJobQueueTest {
    private final AiJobRepository jobRepo = mock(AiJobRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-29T10:00:00Z"), ZoneOffset.UTC);
    private final AiJobQueueImpl queue = new AiJobQueueImpl(jobRepo, new StudyCalendar(clock, "UTC"), clock,
            mock(ApplicationEventPublisher.class), mock(PlanEntitlements.class));

    private final UUID learner = UUID.randomUUID();
    private final UUID grading = UUID.randomUUID();

    @Test
    void anAnswerGradingIsQueuedWhateverTheLearnerHasSpentToday() {
        ReflectionTestUtils.setField(queue, "dailyRequestLimit", 3);
        when(jobRepo.countRequestedSince(eq(learner), any())).thenReturn(3L);

        queue.enqueueAnswerGrading(grading, "{}", "grading:" + grading, "v1", learner);

        ArgumentCaptor<AiJob> saved = ArgumentCaptor.forClass(AiJob.class);
        verify(jobRepo).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getJobType()).isEqualTo(AiJobType.ANSWER_GRADING);
        assertThat(saved.getValue().getTargetId()).isEqualTo(grading);
        assertThat(saved.getValue().getRequestedByUserId()).isEqualTo(learner);
    }

    @Test
    void askingAgainForTheSameGradingQueuesNothingNew() {
        when(jobRepo.findByIdempotencyKey("grading:" + grading)).thenReturn(Optional.of(mock(AiJob.class)));

        queue.enqueueAnswerGrading(grading, "{}", "grading:" + grading, "v1", learner);

        verify(jobRepo, never()).saveAndFlush(any());
    }
}
