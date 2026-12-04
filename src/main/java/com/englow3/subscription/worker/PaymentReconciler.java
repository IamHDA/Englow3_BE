package com.englow3.subscription.worker;

import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import com.englow3.subscription.service.PaymentService;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = "app.payments.enabled", havingValue = "true")
public class PaymentReconciler {
    private final JdbcClient jdbc;
    private final PaymentService service;
    private final AtomicBoolean busy = new AtomicBoolean();
    private final ExecutorService executor = Executors
            .newSingleThreadExecutor(Thread.ofVirtual().name("payment-reconcile-", 0).factory());

    @Scheduled(fixedDelayString = "${app.payments.reconcile-delay:30s}")
    public void dispatch() {
        if (!busy.compareAndSet(false, true))
            return;
        executor.submit(() -> {
            try {
                var ids = jdbc.sql(
                        "select id from payment_orders where status in('CREATING','PENDING') and lease_until<now() order by coalesce(checked_at,created_at),id limit 10")
                        .query(UUID.class).list();
                for (var id : ids)
                    try {
                        service.reconcile(id);
                    } catch (RuntimeException e) {
                        log.warn("Could not reconcile payment order {}: {}", id, e.toString());
                    }
            } finally {
                busy.set(false);
            }
        });
    }

    @PreDestroy
    public void close() {
        executor.shutdownNow();
    }
}
