package com.englow3.exam.worker;

import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import com.englow3.exam.service.ExamSectionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = "app.exam.section-sweep.enabled", havingValue = "true", matchIfMissing = true)
public class ExamSectionSweeper {
    private final JdbcClient jdbc;
    private final ExamSectionService service;

    @Scheduled(fixedDelayString = "${app.exam.section-sweep.delay:30s}")
    public void sweep() {
        var ids = jdbc.sql(
                "select id from exam_attempts where deadline_at is not null and status in('IN_PROGRESS','AWAITING_GRADES','SCORED') order by coalesce(last_reconciled_at,started_at),id limit 30")
                .query(UUID.class).list();
        for (UUID id : ids)
            try {
                service.synchronize(id);
            } catch (RuntimeException e) {
                log.warn("Section reconciliation failed for attempt {}", id);
            }
    }
}
