package com.englow3.grading.worker;

import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.englow3.grading.service.AnswerGradingService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Hands the AI the answers that reached a teacher without a draft because the AI or the automatic grading was off when
 * they were handed in. Runs only where the AI worker runs, so a laptop pointed at a shared database queues nothing.
 */
@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = { "app.grading.ai-backfill.enabled", "app.ai.worker.enabled" }, havingValue = "true")
public class GradingDraftBackfillWorker {
    private static final int BATCH = 10;

    private final AnswerGradingService grading;

    @Scheduled(fixedDelayString = "${app.grading.ai-backfill.interval:5m}", initialDelayString = "${app.grading.ai-backfill.initial-delay:2m}")
    public void backfill() {
        for (UUID gradingId : grading.gradingsMissingDraft(BATCH)) {
            try {
                if (grading.draftMissing(gradingId)) {
                    log.info("Offered grading {} to the AI for a draft", gradingId);
                }
            } catch (RuntimeException failure) {
                log.warn("Grading {} not offered to the AI yet: {}", gradingId, failure.toString());
            }
        }
    }
}
