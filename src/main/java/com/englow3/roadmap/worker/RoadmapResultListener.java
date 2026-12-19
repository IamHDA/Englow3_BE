package com.englow3.roadmap.worker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import com.englow3.exam.api.ExamSittingScored;
import com.englow3.roadmap.service.RoadmapResultSync;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class RoadmapResultListener {

    private static final Logger log = LoggerFactory.getLogger(RoadmapResultListener.class);

    private final RoadmapResultSync sync;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSittingScored(ExamSittingScored event) {
        if (!event.fullMode()) {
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
