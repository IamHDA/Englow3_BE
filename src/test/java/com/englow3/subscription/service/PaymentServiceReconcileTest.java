package com.englow3.subscription.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.ratelimit.UserRateLimiter;
import com.englow3.subscription.entity.PaymentOrder;
import com.englow3.subscription.repository.PaymentOrderRepository;
import com.englow3.subscription.service.impl.PaymentServiceImpl;
import com.englow3.user.api.UserDirectory;

import tools.jackson.databind.ObjectMapper;

/**
 * The reconciler takes the unsettled orders checked longest ago, so every pass that reaches the provider must stamp
 * {@code checked_at} - including the ones that fail - or a handful of failing orders hold the front of that queue.
 */
class PaymentServiceReconcileTest {

    private static final Instant CREATED = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant NOW = CREATED.plusSeconds(120);

    private final PaymentGateway gateway = mock(PaymentGateway.class);
    private final PaymentOrderRepository orderRepo = mock(PaymentOrderRepository.class);

    private final PaymentServiceImpl service = new PaymentServiceImpl(gateway, orderRepo, mock(UserDirectory.class),
            mock(JdbcClient.class), Clock.fixed(NOW, ZoneOffset.UTC), mock(ObjectMapper.class),
            mock(PlatformTransactionManager.class), mock(UserRateLimiter.class), 99_000, 990_000);

    /** Past its 45-second creation lease, inside its 30-minute checkout window, never checked. */
    private final PaymentOrder order = PaymentOrder.create(UUID.randomUUID(), UUID.randomUUID(), "MONTHLY", 99_000,
            CREATED);

    @BeforeEach
    void anUnsettledOrder() {
        when(gateway.available()).thenReturn(true);
        when(orderRepo.findById(order.getId())).thenReturn(Optional.of(order));
        when(orderRepo.lock(order.getId())).thenReturn(Optional.of(order));
    }

    @Test
    void stampsAnOrderWhoseLookupFailedSoItLeavesTheFrontOfTheQueue() {
        when(gateway.lookup(order.getOrderCode()))
                .thenThrow(new ConflictException("PAYMENT_PROVIDER_UNAVAILABLE", "Payment status is unavailable"));

        service.reconcile(order.getId());

        assertThat(order.getCheckedAt()).isEqualTo(NOW);
    }

    @Test
    void leavesAnOrderWhoseLookupFailedOpenBecauseTheProviderMayHaveTakenTheMoney() {
        when(gateway.lookup(order.getOrderCode()))
                .thenThrow(new ConflictException("PAYMENT_PROVIDER_UNAVAILABLE", "Payment status is unavailable"));

        service.reconcile(order.getId());

        assertThat(order.getStatus()).isEqualTo("CREATING");
    }

    @Test
    void stampsAnOrderTheProviderDisagreesWithAndStillReportsTheDisagreement() {
        when(gateway.lookup(order.getOrderCode())).thenReturn(new PaymentGateway.Link("link_12345678",
                order.getOrderCode(), 1_000, 0, "PENDING", "https://pay.payos.vn/web/link_12345678"));

        assertThatThrownBy(() -> service.reconcile(order.getId())).isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getCode()).isEqualTo("PAYMENT_MISMATCH");

        assertThat(order.getCheckedAt()).isEqualTo(NOW);
    }
}
