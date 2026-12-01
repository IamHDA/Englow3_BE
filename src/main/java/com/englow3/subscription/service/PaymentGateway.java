package com.englow3.subscription.service;

import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public interface PaymentGateway {
    boolean available();

    Link create(UUID id, long code, long amount, Instant expiresAt);

    Link lookup(long code);

    boolean verify(JsonNode data, String signature);

    record Link(String id, long orderCode, long amount, long amountPaid, String status, String checkoutUrl) {
    }
}
