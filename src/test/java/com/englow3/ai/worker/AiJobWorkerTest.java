package com.englow3.ai.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import com.englow3.ai.api.AiJobHandler;
import com.englow3.ai.entity.AiJob;
import com.englow3.ai.entity.AiJobType;
import com.englow3.ai.service.AiJobWorkerQueue;

class AiJobWorkerTest {
    @Test
    void shutdownIgnoresLateWakeSignalsWithoutLosingOrClaimingDurableWork() {
        var worker = worker(List.of());
        worker.close();
        worker.queued(new com.englow3.ai.service.AiJobQueued());
        verifyNoInteractions(queue);
    }

    @Test
    void aCommittedSignalStartsWorkWithoutWaitingForTheScheduledSweep() throws Exception {
        AiJob job = job(AiJobType.TUTOR_REPLY);
        when(queue.claimBatch(eq(1), eq(List.of("TUTOR_REPLY", "TUTOR_TRANSCRIPTION")), any())).thenReturn(List.of(job),
                List.of());
        when(queue.claimBatch(eq(1), eq(List.of("PRODUCTIVE_ASSESSMENT", "SPEECH_ASSESSMENT", "ROADMAP_GENERATION",
                "TRANSLATION_ASSESSMENT", "ANSWER_GRADING")), any())).thenReturn(List.of());
        CountDownLatch started = new CountDownLatch(1);
        try (var worker = worker(List.of(handler("TUTOR_REPLY", started::countDown)))) {
            worker.queued(new com.englow3.ai.service.AiJobQueued());
            assertThat(started.await(3, TimeUnit.SECONDS)).isTrue();
        }
        verify(queue).record(eq(job.getId()), eq(job.getStartedAt()), any(), any());
    }

    @Test
    void completingOneJobStartsTheNextWithoutAnotherScheduledSweep() throws Exception {
        AiJob first = job(AiJobType.TUTOR_REPLY), second = job(AiJobType.TUTOR_REPLY);
        when(queue.claimBatch(eq(1), eq(List.of("TUTOR_REPLY", "TUTOR_TRANSCRIPTION")), any()))
                .thenReturn(List.of(first), List.of(second), List.of());
        when(queue.claimBatch(eq(1), eq(List.of("PRODUCTIVE_ASSESSMENT", "SPEECH_ASSESSMENT", "ROADMAP_GENERATION",
                "TRANSLATION_ASSESSMENT", "ANSWER_GRADING")), any())).thenReturn(List.of());
        CountDownLatch completed = new CountDownLatch(2);
        try (var worker = worker(List.of(handler("TUTOR_REPLY", completed::countDown)))) {
            worker.drain();
            assertThat(completed.await(3, TimeUnit.SECONDS)).isTrue();
        }
        verify(queue).record(eq(first.getId()), eq(first.getStartedAt()), any(), any());
        verify(queue).record(eq(second.getId()), eq(second.getStartedAt()), any(), any());
    }

    @Test
    void sleepingAdapterDefersWithoutCallingProviderOrSpendingARetry() {
        AiJob claimed = job(AiJobType.TUTOR_REPLY);
        when(queue.claimBatch(eq(1), eq(List.of("TUTOR_REPLY", "TUTOR_TRANSCRIPTION")), any()))
                .thenReturn(List.of(claimed));
        when(queue.claimBatch(eq(1), eq(List.of("PRODUCTIVE_ASSESSMENT", "SPEECH_ASSESSMENT", "ROADMAP_GENERATION",
                "TRANSLATION_ASSESSMENT", "ANSWER_GRADING")), any())).thenReturn(List.of());
        var readiness = mock(com.englow3.ai.client.AiServiceReadiness.class);
        var handler = mock(AiJobHandler.class);
        when(handler.handles()).thenReturn("TUTOR_REPLY");
        try (var worker = new AiJobWorker(queue, List.of(handler), Duration.ofMinutes(3), Duration.ofSeconds(140),
                Duration.ofSeconds(270), Duration.ofMinutes(30), readiness)) {
            worker.drain();
        }
        verify(queue).defer(claimed.getId(), claimed.getStartedAt(), Duration.ofSeconds(10));
        verify(handler, never()).run(any(), any(), any());
        verify(queue, never()).record(any(), any(), any(), any());
    }

    private final AiJobWorkerQueue queue = mock(AiJobWorkerQueue.class);

    private AiJob job(AiJobType type) {
        AiJob job = AiJob.pending(type, "TARGET", UUID.randomUUID(), "provider", "model", "v1", "{}",
                UUID.randomUUID().toString(), (short) 3);
        job.claim(Instant.now());
        return job;
    }

    private AiJobHandler handler(String type, Runnable action) {
        return new AiJobHandler() {
            public String handles() {
                return type;
            }

            public Outcome run(UUID id, UUID target, String input) {
                action.run();
                return Outcome.succeeded("{}");
            }
        };
    }

    @Test
    void slowSpeakingDoesNotBlockTutorAndDoesNotPreclaimMoreWork() throws Exception {
        AiJob speaking = job(AiJobType.SPEECH_ASSESSMENT), tutor = job(AiJobType.TUTOR_REPLY);
        // Each job once, as the real queue hands it out: a finished job wakes the worker to claim again, and a stub
        // that kept returning the same job ran it twice more whenever that wake-up beat close() on a loaded machine.
        when(queue.claimBatch(eq(1), eq(List.of("TUTOR_REPLY", "TUTOR_TRANSCRIPTION")), any()))
                .thenReturn(List.of(tutor), List.of());
        when(queue
                .claimBatch(eq(1),
                        eq(List.of("PRODUCTIVE_ASSESSMENT", "SPEECH_ASSESSMENT", "ROADMAP_GENERATION",
                                "TRANSLATION_ASSESSMENT", "ANSWER_GRADING")),
                        any())).thenReturn(List.of(speaking), List.of());
        CountDownLatch entered = new CountDownLatch(2), release = new CountDownLatch(1);
        Runnable block = () -> {
            entered.countDown();
            try {
                release.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        try (var worker = worker(List.of(handler("TUTOR_REPLY", block), handler("SPEECH_ASSESSMENT", block)))) {
            worker.drain();
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            worker.drain();
            // A busy lane claims nothing more; the generation lane, idle here, may look again.
            verify(queue, times(1)).claimBatch(eq(1), eq(List.of("TUTOR_REPLY", "TUTOR_TRANSCRIPTION")), any());
            verify(queue, times(1)).claimBatch(eq(1), eq(List.of("PRODUCTIVE_ASSESSMENT", "SPEECH_ASSESSMENT",
                    "ROADMAP_GENERATION", "TRANSLATION_ASSESSMENT", "ANSWER_GRADING")), any());
            release.countDown();
        }
        verify(queue).record(eq(tutor.getId()), eq(tutor.getStartedAt()), any(), any());
        verify(queue).record(eq(speaking.getId()), eq(speaking.getStartedAt()), any(), any());
    }

    @Test
    void handlerExceptionIsRecordedAndNotifiesOnlyAfterTerminalFailure() {
        AiJob job = job(AiJobType.TUTOR_REPLY);
        when(queue.claimBatch(eq(1), eq(List.of("TUTOR_REPLY", "TUTOR_TRANSCRIPTION")), any()))
                .thenReturn(List.of(job));
        when(queue.claimBatch(eq(1), eq(List.of("PRODUCTIVE_ASSESSMENT", "SPEECH_ASSESSMENT", "ROADMAP_GENERATION",
                "TRANSLATION_ASSESSMENT", "ANSWER_GRADING")), any())).thenReturn(List.of());
        when(queue.record(eq(job.getId()), any(), any(), any())).thenReturn(true);
        AiJobHandler handler = mock(AiJobHandler.class);
        when(handler.handles()).thenReturn("TUTOR_REPLY");
        String privateSentinel = "PRIVATE_LEARNER_CONTENT_MUST_NOT_BE_LOGGED";
        when(handler.run(any(), any(), any())).thenThrow(new IllegalStateException(privateSentinel));
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(AiJobWorker.class);
        var capture = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        capture.start();
        logger.addAppender(capture);
        try {
            try (var worker = worker(List.of(handler))) {
                worker.drain();
            }
            assertThat(capture.list)
                    .anyMatch(event -> event.getFormattedMessage().contains("exceptionType=IllegalStateException"));
            assertThat(capture.list).noneMatch(event -> event.getFormattedMessage().contains(privateSentinel)
                    || event.getThrowableProxy() != null);
        } finally {
            logger.detachAppender(capture);
            capture.stop();
        }
        verify(handler).onGaveUp(job.getTargetId(), job.getInputPayload(), "AI_JOB_HANDLER_ERROR");
        verify(handler, never()).complete(any(), any(), any());
    }

    @Test
    void expiredComputationDoesNotPublishItsResult() {
        AiJob job = job(AiJobType.TUTOR_REPLY);
        when(queue.claimBatch(eq(1), eq(List.of("TUTOR_REPLY", "TUTOR_TRANSCRIPTION")), any()))
                .thenReturn(List.of(job));
        when(queue.claimBatch(eq(1), eq(List.of("PRODUCTIVE_ASSESSMENT", "SPEECH_ASSESSMENT", "ROADMAP_GENERATION",
                "TRANSLATION_ASSESSMENT", "ANSWER_GRADING")), any())).thenReturn(List.of());
        try (var worker = new AiJobWorker(queue, List.of(handler("TUTOR_REPLY", () -> {
        })), Duration.ofMinutes(3), Duration.ZERO)) {
            worker.drain();
        }
        verify(queue).record(eq(job.getId()), any(),
                argThat(result -> !result.success() && result.errorCode().equals("AI_JOB_DEADLINE")), any());
    }

    @Test
    void aGenerationStepHasItsOwnLongerRunLimit() {
        AiJob step = job(AiJobType.CONTENT_GENERATION);
        when(queue.claimBatch(eq(1), eq(List.of("CONTENT_GENERATION")), any())).thenReturn(List.of(step));
        // No time at all for grading and the tutor; the generation lane keeps its own budget.
        try (var worker = new AiJobWorker(queue, List.of(handler("CONTENT_GENERATION", () -> {
        })), Duration.ofMinutes(3), Duration.ZERO, Duration.ofSeconds(270), Duration.ofMinutes(30), null)) {
            worker.drain();
        }
        verify(queue).record(eq(step.getId()), any(), argThat(AiJobHandler.Outcome::success), any());
    }

    @Test
    void aGenerationStepQueuedTwentyMinutesAgoStillRunsWhereAGradeWouldExpire() {
        Instant twentyMinutesAgo = Instant.now().minus(Duration.ofMinutes(20));
        AiJob step = job(AiJobType.CONTENT_GENERATION);
        AiJob grade = job(AiJobType.PRODUCTIVE_ASSESSMENT);
        ReflectionTestUtils.setField(step, "createdAt", twentyMinutesAgo);
        ReflectionTestUtils.setField(grade, "createdAt", twentyMinutesAgo);
        when(queue.claimBatch(eq(1), eq(List.of("CONTENT_GENERATION")), any())).thenReturn(List.of(step));
        when(queue.claimBatch(eq(1), eq(List.of("PRODUCTIVE_ASSESSMENT", "SPEECH_ASSESSMENT", "ROADMAP_GENERATION",
                "TRANSLATION_ASSESSMENT", "ANSWER_GRADING")), any())).thenReturn(List.of(grade));
        try (var worker = new AiJobWorker(queue, List.of(handler("CONTENT_GENERATION", () -> {
        }), handler("PRODUCTIVE_ASSESSMENT", () -> {
        })), Duration.ofMinutes(3), Duration.ofSeconds(140), Duration.ofSeconds(270), Duration.ofMinutes(30), null)) {
            worker.drain();
        }
        verify(queue).record(eq(step.getId()), any(), argThat(AiJobHandler.Outcome::success), any());
        verify(queue).record(eq(grade.getId()), any(),
                argThat(result -> !result.success() && result.errorCode().equals("AI_JOB_EXPIRED")), any());
    }

    private AiJobWorker worker(List<AiJobHandler> handlers) {
        return new AiJobWorker(queue, handlers, Duration.ofMinutes(3), Duration.ofSeconds(140));
    }
}
