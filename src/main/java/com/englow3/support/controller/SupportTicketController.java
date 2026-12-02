package com.englow3.support.controller;

import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import com.englow3.shared.page.PageResponse;
import com.englow3.support.dto.request.CreateSupportTicketRequest;
import com.englow3.support.dto.request.SupportImageUploadRequest;
import com.englow3.support.dto.response.SupportTicketResponse;
import com.englow3.support.dto.response.SupportImageUploadResponse;
import com.englow3.support.service.SupportTicketService;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/support/tickets")
@RequiredArgsConstructor
public class SupportTicketController {
    private final SupportTicketService service;

    @GetMapping
    public ResponseEntity<PageResponse<SupportTicketResponse>> mine(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(PageResponse.from(service.mine(page, size).map(SupportTicketResponse::from)));
    }

    @PostMapping
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Ticket created")
    public ResponseEntity<SupportTicketResponse> create(@Valid @RequestBody CreateSupportTicketRequest request) {
        return ResponseEntity.created(URI.create("/api/support/tickets"))
                .body(SupportTicketResponse.from(service.create(request.toCommand())));
    }

    @PostMapping("/image-uploads")
    public ResponseEntity<SupportImageUploadResponse> upload(@Valid @RequestBody SupportImageUploadRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SupportImageUploadResponse
                .from(service.startImageUpload(request.contentType(), request.contentLength())));
    }
}
