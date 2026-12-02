package com.englow3.subscription.helper;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.JsonNode;

/** payOS payment-request/webhook canonicalization. Payout signatures use a different contract. */
public final class PayOsSignature {
    private PayOsSignature() {
    }

    public static String canonical(JsonNode data) {
        if (data == null || !data.isObject())
            throw new IllegalArgumentException("Payment data must be an object");
        var entries = new TreeMap<String, String>();
        data.properties().forEach(e -> {
            var v = e.getValue();
            String value = v.isNull() ? "" : v.isString() ? v.asString() : v.toString();
            if ("null".equals(value) || "undefined".equals(value))
                value = "";
            entries.put(e.getKey(), value);
        });
        return entries.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                .collect(java.util.stream.Collectors.joining("&"));
    }

    public static String sign(String content, String key) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot initialize payment authentication", e);
        }
    }

    public static boolean verify(JsonNode data, String supplied, String key) {
        return supplied != null && supplied.matches("[0-9a-fA-F]{64}") && MessageDigest
                .isEqual(HexFormat.of().parseHex(sign(canonical(data), key)), HexFormat.of().parseHex(supplied));
    }
}
