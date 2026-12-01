package com.englow3.grading.controller;

import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import com.englow3.grading.service.GradingReviewService;
import com.englow3.grading.dto.result.ReviewGradingResult;
import com.englow3.shared.page.PageResponse;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/gradings")
@PreAuthorize("hasAnyRole('STAFF','ADMIN')")
public class GradingReviewController {
    private final GradingReviewService service;

    @GetMapping("/reviewers")
    public ResponseEntity<java.util.List<GradingReviewService.Reviewer>> reviewers() {
        return ResponseEntity.ok(service.reviewers());
    }

    @GetMapping
    public ResponseEntity<PageResponse<ReviewGradingResult>> list(@RequestParam(required = false) String status,
            @PageableDefault(size = 20) Pageable page) {
        return ResponseEntity.ok(PageResponse.from(service.list(status, page)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ReviewGradingResult> detail(@PathVariable UUID id) {
        return ResponseEntity.ok(service.detail(id));
    }

    public record Assignment(@Min(1) int revision, UUID expectedAssignee, @NotNull UUID reviewer,
            @NotBlank @Size(max = 2000) String note) {
    }

    public record Review(@Min(1) int revision, @NotBlank @Size(max = 24000) String report,
            @Size(max = 30000) String transcript, @NotBlank @Size(max = 2000) String note) {
    }

    @PostMapping("/{id}/assign")
    public ResponseEntity<ReviewGradingResult> assign(@PathVariable UUID id, @Valid @RequestBody Assignment body) {
        return ResponseEntity
                .ok(service.assign(id, body.revision(), body.expectedAssignee(), body.reviewer(), body.note()));
    }

    @PostMapping("/{id}/review")
    public ResponseEntity<ReviewGradingResult> review(@PathVariable UUID id, @Valid @RequestBody Review body) {
        return ResponseEntity.ok(service.review(id, body.revision(), body.report(), body.transcript(), body.note()));
    }

    @PostMapping("/{id}/correct")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ReviewGradingResult> correct(@PathVariable UUID id, @Valid @RequestBody Review body) {
        return ResponseEntity.ok(service.correct(id, body.revision(), body.report(), body.note()));
    }
}
