package com.englow3.subscription.service.impl;

import java.net.URI;
import java.time.*;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import com.englow3.subscription.service.PaymentGateway;
import com.englow3.subscription.helper.PayOsSignature;
import com.englow3.shared.error.*;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;

@Service
public class PayOsGatewayImpl implements PaymentGateway {
    private final boolean enabled;
    private final String clientId, apiKey, checksum, returnBase;
    private final RestClient client;
    private final ObjectMapper json;

    public PayOsGatewayImpl(ObjectMapper json, @Value("${app.payments.enabled:false}") boolean enabled,
            @Value("${app.payments.payos.client-id:}") String clientId,
            @Value("${app.payments.payos.api-key:}") String apiKey,
            @Value("${app.payments.payos.checksum-key:}") String checksum,
            @Value("${app.payments.return-base-url:}") String returnBase,
            @Value("${app.payments.payos.base-url:https://api-merchant.payos.vn}") String base) {
        this.json = json;
        this.enabled = enabled;
        this.clientId = clientId;
        this.apiKey = apiKey;
        this.checksum = checksum;
        this.returnBase = returnBase.replaceAll("/+$", "");
        URI target = URI.create(base);
        if (!"https".equals(target.getScheme())
                && !java.util.Set.of("127.0.0.1", "localhost").contains(target.getHost()))
            throw new IllegalArgumentException("Payment gateway must use HTTPS");
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(20));
        client = RestClient.builder().baseUrl(base).requestFactory(factory).defaultHeader("x-client-id", clientId)
                .defaultHeader("x-api-key", apiKey).build();
    }

    public boolean available() {
        return enabled && !clientId.isBlank() && !apiKey.isBlank() && !checksum.isBlank() && validReturn();
    }

    private boolean validReturn() {
        try {
            var uri = URI.create(returnBase);
            return uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                    && uri.getHost() != null && ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())
                            && java.util.Set.of("127.0.0.1", "localhost").contains(uri.getHost()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public Link create(UUID id, long code, long amount, Instant expiresAt) {
        if (!available())
            throw new ConflictException("BILLING_UNAVAILABLE", "Payment checkout has not been configured");
        String returnUrl = returnBase + "/pricing?payment=" + id, cancelUrl = returnUrl + "&cancelled=1",
                description = "E" + id.toString().replace("-", "").substring(0, 8);
        var signed = json.createObjectNode().put("amount", amount).put("cancelUrl", cancelUrl)
                .put("description", description).put("orderCode", code).put("returnUrl", returnUrl);
        var body = signed.deepCopy().put("expiredAt", expiresAt.getEpochSecond()).put("signature",
                PayOsSignature.sign(PayOsSignature.canonical(signed), checksum));
        try {
            return link(
                    json.readTree(client.post().uri("/v2/payment-requests").body(body).retrieve().body(String.class)));
        } catch (RuntimeException e) {
            throw new ConflictException("PAYMENT_PROVIDER_UNAVAILABLE",
                    "Checkout is being verified; refresh the order before retrying");
        }
    }

    public Link lookup(long code) {
        try {
            return link(
                    json.readTree(client.get().uri("/v2/payment-requests/{id}", code).retrieve().body(String.class)));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404)
                return null;
            throw new ConflictException("PAYMENT_PROVIDER_UNAVAILABLE", "Payment status is unavailable");
        } catch (ConflictException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ConflictException("PAYMENT_PROVIDER_UNAVAILABLE", "Payment status is unavailable");
        }
    }

    private Link link(JsonNode root) {
        if (root == null || !"00".equals(root.path("code").asString()) || !root.path("data").isObject())
            throw new IllegalArgumentException("Invalid payment response");
        var data = root.get("data");
        String id = data.path("paymentLinkId").asString(data.path("id").asString(""));
        if (!id.matches("[a-zA-Z0-9_-]{8,100}"))
            throw new IllegalArgumentException("Invalid payment identity");
        String url = data.path("checkoutUrl").asString("https://pay.payos.vn/web/" + id);
        var parsed = URI.create(url);
        if (!"https".equals(parsed.getScheme()) || !"pay.payos.vn".equals(parsed.getHost())
                || parsed.getUserInfo() != null || parsed.getPort() != -1)
            throw new IllegalArgumentException("Invalid checkout destination");
        if (!data.path("amount").isIntegralNumber() || !data.path("orderCode").isIntegralNumber())
            throw new IllegalArgumentException("Invalid payment totals");
        return new Link(id, data.path("orderCode").longValue(), data.path("amount").longValue(),
                data.path("amountPaid").asLong(0), data.path("status").asString("PENDING"), url);
    }

    public boolean verify(JsonNode data, String signature) {
        return !checksum.isBlank() && PayOsSignature.verify(data, signature, checksum);
    }
}
