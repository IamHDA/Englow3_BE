package com.englow3.support.controller;

import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import com.englow3.shared.page.PageResponse;
import com.englow3.shared.security.Roles;
import com.englow3.support.dto.request.HandleSupportTicketRequest;
import com.englow3.support.dto.response.SupportTicketResponse;
import com.englow3.support.entity.SupportTicketStatus;
import com.englow3.support.service.SupportTicketService;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/admin/support/tickets")
@PreAuthorize(Roles.BACK_OFFICE)
@RequiredArgsConstructor
public class AdminSupportTicketController {
    private final SupportTicketService service;

    @GetMapping
    public ResponseEntity<PageResponse<SupportTicketResponse>> queue(
            @RequestParam(required = false) SupportTicketStatus status, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(PageResponse.from(service.queue(status, page, size).map(SupportTicketResponse::from)));
    }

    @PutMapping("/{id}")
    public ResponseEntity<SupportTicketResponse> handle(@PathVariable UUID id,
            @Valid @RequestBody HandleSupportTicketRequest request) {
        return ResponseEntity.ok(SupportTicketResponse.from(service.respond(id, request.toCommand())));
    }
}
