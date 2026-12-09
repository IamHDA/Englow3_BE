package com.englow3.roadmap.worker;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.exam.api.ExamSittingScored;
import com.englow3.roadmap.service.RoadmapResultSync;

class RoadmapResultListenerTest {

    private final RoadmapResultSync sync = mock(RoadmapResultSync.class);
    private final RoadmapResultListener listener = new RoadmapResultListener(sync);
    private final UUID learner = UUID.randomUUID();
    private final UUID paper = UUID.randomUUID();

    @Test
    void passesAFullSittingOn() {
        UUID attempt = UUID.randomUUID();
        listener.onSittingScored(new ExamSittingScored(attempt, learner, paper, true));

        verify(sync).examSittingScored(learner, attempt);
    }

    @Test
    void ignoresAPracticeOfChosenParts() {
        listener.onSittingScored(new ExamSittingScored(UUID.randomUUID(), learner, paper, false));

        verifyNoInteractions(sync);
    }

    /** The score is already saved; the learner must not see their submission fail because the roadmap lagged. */
    @Test
    void neverFailsTheScoreItWasToldAbout() {
        doThrow(new IllegalStateException("database blip")).when(sync).examSittingScored(any(), any());

        assertThatCode(() -> listener.onSittingScored(new ExamSittingScored(UUID.randomUUID(), learner, paper, true)))
                .doesNotThrowAnyException();
    }
}
