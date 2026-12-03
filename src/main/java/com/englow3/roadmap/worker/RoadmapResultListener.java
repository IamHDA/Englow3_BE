package com.englow3.roadmap.worker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import com.englow3.exam.api.ExamSittingScored;
import com.englow3.roadmap.service.RoadmapResultSync;

import lombok.RequiredArgsConstructor;

/**
 * Hears that a sitting was scored, once the score has committed, and records level checks and moves roadmaps on
 * straight away - whether or not the learner ever opens the roadmap page.
 * <p>
 * A failure here is logged and left to the periodic sweep: the score itself is already saved and must not be reported
 * to the learner as failed because the roadmap could not keep up.
 */
@Component
@RequiredArgsConstructor
public class RoadmapResultListener {

    private static final Logger log = LoggerFactory.getLogger(RoadmapResultListener.class);

    private final RoadmapResultSync sync;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSittingScored(ExamSittingScored event) {
        if (!event.full()) {
            // A practice of chosen parts is neither a level check nor a milestone.
            return;
        }
        try {
            sync.examSittingScored(event.userId(), event.attemptId());
        } catch (RuntimeException failure) {
            log.warn("Roadmap did not take sitting {} yet; the sweep will retry: {}", event.attemptId(),
                    failure.toString());
        }
    }
}
