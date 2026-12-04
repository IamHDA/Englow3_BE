package com.englow3.subscription.service.impl;

import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.englow3.subscription.service.*;
import com.englow3.subscription.entity.PaymentOrder;
import com.englow3.subscription.repository.PaymentOrderRepository;
import com.englow3.subscription.dto.PaymentOrderResult;
import com.englow3.user.api.UserDirectory;
import com.englow3.shared.error.*;
import com.englow3.shared.ratelimit.UserRateLimiter;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
public class PaymentServiceImpl implements PaymentService {
    private final PaymentGateway gateway;
    private final PaymentOrderRepository orderRepo;
    private final UserDirectory users;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final UserRateLimiter limiter;
    private final long monthly, yearly;

    public PaymentServiceImpl(PaymentGateway gateway, PaymentOrderRepository orderRepo, UserDirectory users,
            JdbcClient jdbc, Clock clock, ObjectMapper json, PlatformTransactionManager manager,
            UserRateLimiter limiter, @Value("${app.plans.pro.price-vnd-monthly:99000}") long monthly,
            @Value("${app.plans.pro.price-vnd-yearly:990000}") long yearly) {
        this.gateway = gateway;
        this.orderRepo = orderRepo;
        this.users = users;
        this.jdbc = jdbc;
        this.clock = clock;
        this.json = json;
        this.tx = new TransactionTemplate(manager);
        this.limiter = limiter;
        this.monthly = monthly;
        this.yearly = yearly;
    }

    public boolean available() {
        return gateway.available() && monthly > 0 && yearly > 0;
    }

    public List<PaymentOrderResult> mine() {
        return orderRepo.findTop20ByUserIdOrderByCreatedAtDesc(users.requireCurrentUserId()).stream()
                .map(PaymentOrderResult::from).toList();
    }

    private record Reserved(PaymentOrder order, boolean ownedClaim, boolean fresh) {
    }

    public PaymentOrderResult start(UUID key, String period) {
        if (key == null || !Set.of("MONTHLY", "YEARLY").contains(period))
            throw new BadRequestException("BILLING_REQUEST_INVALID",
                    "Choose MONTHLY or YEARLY and supply an idempotency key");
        if (!available())
            throw new ConflictException("BILLING_UNAVAILABLE", "Payment checkout is not configured");
        UUID actor = users.requireCurrentUserId();
        Reserved reserved = tx.execute(status -> {
            orderRepo.lockUser(actor.toString());
            var existing = orderRepo.findByUserIdAndClientKey(actor, key);
            if (existing.isPresent()) {
                var o = existing.get();
                if (!o.getBillingPeriod().equals(period))
                    throw new ConflictException("BILLING_REQUEST_CHANGED",
                            "This request key belongs to another billing period");
                return new Reserved(o, o.reclaim(clock.instant()), false);
            }
            limiter.check(actor, "billing-start", 5, Duration.ofMinutes(10));
            var order = orderRepo.saveAndFlush(PaymentOrder.create(actor, key, period,
                    "MONTHLY".equals(period) ? monthly : yearly, clock.instant()));
            return new Reserved(order, true, true);
        });
        var o = reserved.order();
        if (reserved.ownedClaim()) {
            try {
                PaymentGateway.Link link = reserved.fresh() ? null : gateway.lookup(o.getOrderCode());
                if (link == null)
                    link = gateway.create(o.getId(), o.getOrderCode(), o.getAmount(), o.getExpiresAt());
                attach(o.getId(), o.getCreationToken(), link);
                if ("PAID".equals(link.status()))
                    settle(o.getId(), link, "link:" + link.id());
            } catch (RuntimeException unavailable) {
                // The provider may have created the order before a timeout. Preserve its identity; a retry/reconciler
                // recovers it.
                log.warn("Could not open checkout for payment order {}: {}", o.getId(), unavailable.toString());
            }
        }
        return PaymentOrderResult.from(orderRepo.findById(o.getId()).orElseThrow());
    }

    private void attach(UUID id, UUID claim, PaymentGateway.Link link) {
        tx.executeWithoutResult(status -> {
            var o = orderRepo.lock(id).orElseThrow();
            validate(o, link);
            o.attach(claim, link.id(), link.checkoutUrl());
            o.checked(clock.instant());
        });
    }

    private void validate(PaymentOrder order, PaymentGateway.Link link) {
        if (link.orderCode() != order.getOrderCode() || link.amount() != order.getAmount())
            throw new BadRequestException("PAYMENT_MISMATCH", "Payment totals do not match the order");
    }

    public PaymentOrderResult refresh(UUID id) {
        var o = orderRepo.findById(id).filter(v -> Objects.equals(v.getUserId(), users.requireCurrentUserId()))
                .orElseThrow(() -> new NotFoundException("PAYMENT_NOT_FOUND", "Order not found"));
        reconcile(o.getId());
        return PaymentOrderResult.from(orderRepo.findById(id).orElseThrow());
    }

    /**
     * Every pass that reaches the provider stamps {@code checked_at}, whether it succeeds or not. The reconciler takes
     * the ten unsettled orders checked longest ago, so an order whose lookup keeps failing must still go to the back of
     * that queue - left unstamped, ten such orders would hold the front for good and a paid order whose webhook was
     * missed would never be reached. A failed lookup does not close the order: the provider may have taken the money,
     * and a closed order is never reconciled again.
     */
    public void reconcile(UUID id) {
        var found = orderRepo.findById(id);
        if (found.isEmpty() || "PAID".equals(found.get().getStatus()) || !gateway.available())
            return;
        var o = found.get();
        if ("CREATING".equals(o.getStatus()) && clock.instant().isBefore(o.getLeaseUntil()))
            return;
        try {
            reconcileWithProvider(o);
        } catch (RuntimeException failure) {
            try {
                markChecked(id);
            } catch (RuntimeException stampFailure) {
                failure.addSuppressed(stampFailure);
            }
            throw failure;
        }
    }

    private void markChecked(UUID id) {
        tx.executeWithoutResult(s -> orderRepo.lock(id).ifPresent(v -> v.checked(clock.instant())));
    }

    private void reconcileWithProvider(PaymentOrder o) {
        UUID id = o.getId();
        PaymentGateway.Link link;
        try {
            link = gateway.lookup(o.getOrderCode());
        } catch (RuntimeException failure) {
            log.warn("Could not look up payment order {} at the provider: {}", id, failure.toString());
            markChecked(id);
            return;
        }
        if (link != null) {
            attach(id, o.getCreationToken(), link);
            if ("PAID".equals(link.status()) && link.amountPaid() >= o.getAmount()) {
                settle(id, link, "link:" + link.id());
                return;
            }
            if (Set.of("CANCELLED", "EXPIRED").contains(link.status()))
                tx.executeWithoutResult(s -> orderRepo.lock(id).ifPresent(v -> v.close(link.status())));
        }
        tx.executeWithoutResult(s -> orderRepo.lock(id).ifPresent(v -> {
            v.checked(clock.instant());
            if (!clock.instant().isBefore(v.getExpiresAt()))
                v.close("EXPIRED");
        }));
    }

    private void settle(UUID id, PaymentGateway.Link link, String reference) {
        tx.executeWithoutResult(status -> {
            var o = orderRepo.lock(id).orElseThrow();
            validate(o, link);
            if ("PAID".equals(o.getStatus()))
                return;
            boolean reused = jdbc
                    .sql("select exists(select 1 from payment_receipts where provider_reference=:r and order_id<>:id)")
                    .param("r", reference).param("id", id).query(Boolean.class).single();
            if (reused)
                throw new ConflictException("PAYMENT_REFERENCE_REUSED", "The receipt belongs to another order");
            if (!o.paid(link.amount(), link.id(), clock.instant()))
                return;
            jdbc.sql(
                    "insert into payment_receipts(id,order_id,provider_reference,amount,received_at) values(:key,:id,:reference,:amount,:at)")
                    .param("key", UUID.randomUUID()).param("id", id).param("reference", reference)
                    .param("amount", o.getAmount()).param("at", java.sql.Timestamp.from(clock.instant())).update();
            if (o.getUserId() != null)
                jdbc.sql(
                        """
                                insert into user_subscriptions(user_id,plan,billing_period,current_period_end,source,external_reference)
                                values(:u,'PRO',:period,now()+case when :period='MONTHLY' then interval '1 month' else interval '1 year' end,'GATEWAY',:reference)
                                on conflict(user_id) do update set plan='PRO',billing_period=excluded.billing_period,
                                  current_period_end=greatest(now(),user_subscriptions.current_period_end)+case when :period='MONTHLY' then interval '1 month' else interval '1 year' end,
                                  source='GATEWAY',external_reference=excluded.external_reference,updated_at=now()
                                """)
                        .param("u", o.getUserId()).param("period", o.getBillingPeriod())
                        .param("reference", o.getId().toString()).update();
        });
    }

    public void webhook(byte[] payload) {
        JsonNode root;
        try {
            root = json.readTree(payload);
        } catch (RuntimeException e) {
            throw new BadRequestException("PAYMENT_WEBHOOK_INVALID", "Invalid payment callback");
        }
        var data = root == null ? null : root.path("data");
        if (data == null || !data.isObject() || !gateway.verify(data, root.path("signature").asString("")))
            throw new com.englow3.shared.error.ForbiddenException("PAYMENT_SIGNATURE_INVALID",
                    "Invalid payment signature");
        if (!root.path("success").asBoolean(false) || !"00".equals(data.path("code").asString("")))
            return;
        if (!data.path("orderCode").isIntegralNumber() || !data.path("amount").isIntegralNumber()
                || !"VND".equals(data.path("currency").asString("")))
            throw new BadRequestException("PAYMENT_WEBHOOK_INVALID", "Invalid payment totals or currency");
        long code = data.path("orderCode").longValue();
        UUID id = tx.execute(s -> orderRepo.lockCode(code).map(PaymentOrder::getId).orElse(null));
        // payOS sends a signed sample while confirming a webhook. Unknown orders have no side effects.
        if (id == null)
            return;
        var o = orderRepo.findById(id).orElseThrow();
        long amount = data.path("amount").longValue();
        if (amount != o.getAmount()) {
            reconcile(id);
            return;
        }
        String link = data.path("paymentLinkId").asString(""), reference = data.path("reference").asString("");
        if (!link.matches("[a-zA-Z0-9_-]{8,100}") || reference.isBlank() || reference.length() > 200)
            throw new BadRequestException("PAYMENT_WEBHOOK_INVALID", "Invalid receipt identity");
        settle(id, new PaymentGateway.Link(link, code, amount, amount, "PAID", "https://pay.payos.vn/web/" + link),
                reference);
    }
}
