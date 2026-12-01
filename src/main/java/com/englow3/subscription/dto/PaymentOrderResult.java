package com.englow3.subscription.dto;

import java.time.Instant;
import java.util.UUID;
import com.englow3.subscription.entity.PaymentOrder;

public record PaymentOrderResult(UUID id, String billingPeriod, long amount, String currency, String status,
        String checkoutUrl, Instant expiresAt, Instant paidAt) {
    public static PaymentOrderResult from(PaymentOrder o) {
        return new PaymentOrderResult(o.getId(), o.getBillingPeriod(), o.getAmount(), "VND", o.getStatus(),
                o.getCheckoutUrl(), o.getExpiresAt(), o.getPaidAt());
    }
}
