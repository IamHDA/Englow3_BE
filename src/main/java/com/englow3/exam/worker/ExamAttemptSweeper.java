package com.englow3.exam.worker;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.service.ExamSectionSweepService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = "app.exam.attempt-sweep.enabled", havingValue = "true", matchIfMissing = true)
public class ExamAttemptSweeper {

    private static final PageRequest PAGE = PageRequest.of(0, 50);

    private final ExamSectionSweepService sections;
    private final ExamAttemptRepository attemptRepo;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${app.exam.attempt-sweep.interval:30s}", initialDelayString = "${app.exam.attempt-sweep.initial-delay:1m}")
    public void sweep() {
        List<UUID> attemptIds = new ArrayList<>(
                attemptRepo.findIdsDueForSweep(clock.instant().minus(ExamAttempt.HAND_IN_GRACE), PAGE));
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
