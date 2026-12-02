package com.englow3.subscription.entity;

import java.time.*;
import java.util.UUID;
import com.englow3.shared.persistence.BasePersistedEntity;
import com.englow3.shared.error.*;
import jakarta.persistence.*;
import lombok.Getter;

@Entity
@Table(name = "payment_orders")
@Getter
public class PaymentOrder extends BasePersistedEntity {
    private UUID userId;
    private UUID clientKey;
    private long orderCode;
    private String billingPeriod;
    private long amount;
    private String status;
    private String paymentLinkId;
    private String checkoutUrl;
    private UUID creationToken;
    private Instant leaseUntil;
    private Instant createdAt;
    private Instant expiresAt;
    private Instant paidAt;
    private Instant checkedAt;

    public void checked(Instant now) {
        checkedAt = now;
    }

    @Version
    private long version;

    protected PaymentOrder() {
    }

    public static PaymentOrder create(UUID user, UUID key, String period, long amount, Instant now) {
        if (!java.util.Set.of("MONTHLY", "YEARLY").contains(period) || amount <= 0)
            throw new BadRequestException("BILLING_REQUEST_INVALID", "Invalid billing period or price");
        var o = new PaymentOrder();
        o.id = UUID.randomUUID();
        o.userId = user;
        o.clientKey = key;
        o.orderCode = 1 + (o.id.getMostSignificantBits() & 0x000fffffffffffffL);
        o.billingPeriod = period;
        o.amount = amount;
        o.status = "CREATING";
        o.creationToken = UUID.randomUUID();
        o.createdAt = now;
        o.expiresAt = now.plus(Duration.ofMinutes(30));
        o.leaseUntil = now.plusSeconds(45);
        return o;
    }

    public boolean reclaim(Instant now) {
        if (!"CREATING".equals(status) || now.isBefore(leaseUntil) || !now.isBefore(expiresAt))
            return false;
        creationToken = UUID.randomUUID();
        leaseUntil = now.plusSeconds(45);
        return true;
    }

    public void attach(UUID token, String link, String url) {
        if (!creationToken.equals(token))
            return;
        if (paymentLinkId != null && !paymentLinkId.equals(link))
            throw new ConflictException("PAYMENT_LINK_CHANGED", "Payment identity changed");
        paymentLinkId = link;
        checkoutUrl = url;
        if ("CREATING".equals(status))
            status = "PENDING";
    }

    public boolean paid(long amount, String link, Instant now) {
        if (this.amount != amount || link == null || paymentLinkId != null && !paymentLinkId.equals(link))
            throw new BadRequestException("PAYMENT_MISMATCH", "Payment does not match the order");
        if ("PAID".equals(status))
            return false;
        paymentLinkId = link;
        paidAt = now;
        status = "PAID";
        return true;
    }

    public void close(String state) {
        if (!java.util.Set.of("CANCELLED", "EXPIRED").contains(state))
            throw new IllegalArgumentException("Invalid payment terminal state");
        if (!"PAID".equals(status))
            status = state;
    }
}
