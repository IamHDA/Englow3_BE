package com.englow3.exam.worker;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.service.ExamAttemptSectionService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Keeps attempts over a submission window moving when nobody is there: a section whose clock ran out is handed in from
 * the last draft, an attempt past its deadline is settled, and one waiting on marks takes in what grading holds and
 * expires once the grading window is over. Each attempt in its own transaction, so one failure does not hold up the
 * rest.
 */
@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = "app.exam.attempt-sweep.enabled", havingValue = "true", matchIfMissing = true)
public class ExamAttemptSweeper {

    private static final PageRequest PAGE = PageRequest.of(0, 50);

    private final ExamAttemptSectionService sections;
    private final ExamAttemptRepository attemptRepo;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${app.exam.attempt-sweep.interval:30s}", initialDelayString = "${app.exam.attempt-sweep.initial-delay:1m}")
    public void sweep() {
        List<UUID> attemptIds = new ArrayList<>(attemptRepo.findIdsDueForSweep(clock.instant(), PAGE));
        attemptIds.addAll(attemptRepo.findIdsAwaitingGrades(PAGE));
        for (UUID attemptId : attemptIds) {
            try {
                sections.sweep(attemptId);
            } catch (RuntimeException failure) {
                log.warn("Exam attempt {} not swept yet: {}", attemptId, failure.toString());
            }
        }
    }
}
