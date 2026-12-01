package com.englow3.subscription.controller;

import java.io.IOException;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import jakarta.servlet.http.HttpServletRequest;
import com.englow3.subscription.service.PaymentService;
import com.englow3.shared.error.ApiErrorResponse;
import com.englow3.shared.logging.TraceIdFilter;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
public class PaymentWebhookController {
    private final PaymentService service;

    @PostMapping(value = "/api/billing/webhooks/payos", consumes = "application/json")
    public ResponseEntity<?> webhook(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(32769);
        if (body.length > 32768)
            return ResponseEntity.status(413).body(ApiErrorResponse.of("REQUEST_TOO_LARGE",
                    "Callback exceeds the size limit", TraceIdFilter.current()));
        service.webhook(body);
        return ResponseEntity.ok(MapResponse.OK);
    }

    private record MapResponse(String code) {
        private static final MapResponse OK = new MapResponse("00");
    }
}
