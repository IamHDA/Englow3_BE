package com.englow3.subscription.controller;

import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import com.englow3.subscription.service.PaymentService;
import com.englow3.subscription.dto.PaymentOrderResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/account/billing")
public class PaymentController {
    private final PaymentService service;

    public record Settings(boolean available) {
    }

    public record Start(@NotNull UUID clientKey, @NotNull @Pattern(regexp = "MONTHLY|YEARLY") String billingPeriod) {
    }

    @GetMapping
    public ResponseEntity<Settings> settings() {
        return ResponseEntity.ok(new Settings(service.available()));
    }

    @GetMapping("/orders")
    public ResponseEntity<List<PaymentOrderResult>> mine() {
        return ResponseEntity.ok(service.mine());
    }

    @PostMapping("/orders")
    public ResponseEntity<PaymentOrderResult> start(@Valid @RequestBody Start request) {
        return ResponseEntity.ok(service.start(request.clientKey(), request.billingPeriod()));
    }

    @GetMapping("/orders/{id}")
    public ResponseEntity<PaymentOrderResult> refresh(@PathVariable UUID id) {
        return ResponseEntity.ok(service.refresh(id));
    }
}
