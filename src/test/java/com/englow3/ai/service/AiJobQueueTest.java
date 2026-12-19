package com.englow3.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import com.englow3.ai.api.AiJobHandler;
import com.englow3.ai.entity.AiJob;
import com.englow3.ai.entity.AiJobStatus;
import com.englow3.ai.entity.AiJobType;
import com.englow3.ai.repository.AiJobRepository;
import com.englow3.shared.time.StudyCalendar;

class AiJobQueueTest {
    private final AiJobRepository jobRepo = mock(AiJobRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-29T10:00:00Z"), ZoneOffset.UTC);
    private final AiJobWorkerQueue queue = new AiJobWorkerQueue(jobRepo, new StudyCalendar(clock, "UTC"), clock,
            mock(ApplicationEventPublisher.class));

    private final UUID learner = UUID.randomUUID();
    private final UUID grading = UUID.randomUUID();

    @Test
    void anAnswerGradingIsQueuedWithoutTheQueueRefusingIt() {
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

    @Test
    void remainingAllowanceIsTheLimitLessWhatWasCountedSinceTheStartOfTheDayNeverBelowZero() {
        ReflectionTestUtils.setField(queue, "dailyRequestLimit", 10);
        when(jobRepo.countRequestedSince(eq(learner), eq(Instant.parse("2026-11-29T00:00:00Z")))).thenReturn(4L);

        assertThat(queue.remainingDailyAllowance(learner)).isEqualTo(6);
        assertThat(queue.hasDailyAllowance(learner)).isTrue();

        when(jobRepo.countRequestedSince(eq(learner), any())).thenReturn(15L);

        assertThat(queue.remainingDailyAllowance(learner)).isZero();
        assertThat(queue.hasDailyAllowance(learner)).isFalse();
    }

    @Test
    void remainingAllowanceIsTheLimitLessWhatWasSpentToday() {
        ReflectionTestUtils.setField(queue, "dailyRequestLimit", 10);
        when(jobRepo.countRequestedSince(eq(learner), any())).thenReturn(4L);

        assertThat(queue.remainingDailyAllowance(learner)).isEqualTo(6);
    }

    @Test
    void aRateLimitedJobWaitsTheProvidersWholeMinuteBeforeItsNextTry() {
        AiJob job = runningJob();

        queue.recordAndCheckGaveUp(job.getId(), AiJobHandler.Outcome
                .transientFailure("AI_PROVIDER_HTTP_429", "rate limited").retryAfter(Duration.ofSeconds(3)));

        assertThat(job.getStatus()).isEqualTo(AiJobStatus.PENDING);
        assertThat(job.getNextRetryAt()).isAfterOrEqualTo(clock.instant().plus(Duration.ofMinutes(1)));
    }

    @Test
    void anyOtherPassingFailureKeepsTheShortBackoff() {
        AiJob job = runningJob();

        queue.recordAndCheckGaveUp(job.getId(), AiJobHandler.Outcome.transientFailure("AI_PROVIDER_HTTP_503", "down"));

        assertThat(job.getStatus()).isEqualTo(AiJobStatus.PENDING);
        assertThat(job.getNextRetryAt()).isBefore(clock.instant().plus(Duration.ofSeconds(10)));
    }

    private AiJob runningJob() {
        AiJob job = AiJob.pending(AiJobType.ROADMAP_GENERATION, "LEARNING_ROADMAP", UUID.randomUUID(), "llm", "model",
                "v1", "{}", "roadmap:" + UUID.randomUUID(), (short) 3, learner);
        job.claim(clock.instant());
        when(jobRepo.lockById(job.getId())).thenReturn(Optional.of(job));
        return job;
    }

    @Test
    void remainingAllowanceIsZeroWhileThePlatformCeilingIsReached() {
        ReflectionTestUtils.setField(queue, "dailyRequestLimit", 10);
        ReflectionTestUtils.setField(queue, "platformDailyRequestLimit", 100);
        when(jobRepo.countByQueueScopeAndCreatedAtGreaterThanEqual(any(), any())).thenReturn(100L);

        assertThat(queue.remainingDailyAllowance(learner)).isZero();
    }
}
