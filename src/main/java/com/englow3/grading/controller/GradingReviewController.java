package com.englow3.grading.controller;

import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.englow3.grading.dto.request.AssignGradingRequest;
import com.englow3.grading.dto.request.RequestAiDraftRequest;
import com.englow3.grading.dto.request.ReviewGradingRequest;
import com.englow3.grading.dto.response.ReviewGradingResponse;
import com.englow3.grading.dto.response.ReviewerResponse;
import com.englow3.grading.service.GradingReviewService;
import com.englow3.shared.page.PageResponse;
import com.englow3.shared.security.Roles;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/gradings")
@PreAuthorize(Roles.BACK_OFFICE)
public class GradingReviewController {
    private final GradingReviewService gradingReviewService;

    @GetMapping("/reviewers")
    public ResponseEntity<List<ReviewerResponse>> reviewers() {
        return ResponseEntity.ok(gradingReviewService.reviewers().stream().map(ReviewerResponse::from).toList());
    }

    @GetMapping
    public ResponseEntity<PageResponse<ReviewGradingResponse>> list(@RequestParam(required = false) String status,
            @RequestParam(required = false) String skill, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(PageResponse
                .from(gradingReviewService.list(status, skill, page, size).map(ReviewGradingResponse::from)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ReviewGradingResponse> detail(@PathVariable UUID id) {
        return ResponseEntity.ok(ReviewGradingResponse.from(gradingReviewService.detail(id)));
    }

    @PostMapping("/{id}/assign")
    public ResponseEntity<ReviewGradingResponse> assign(@PathVariable UUID id,
            @Valid @RequestBody AssignGradingRequest request) {
        return ResponseEntity.ok(ReviewGradingResponse.from(gradingReviewService.assign(id, request.revision(),
                request.expectedAssignee(), request.reviewer(), request.note())));
    }

    @PostMapping("/{id}/review")
    public ResponseEntity<ReviewGradingResponse> review(@PathVariable UUID id,
            @Valid @RequestBody ReviewGradingRequest request) {
        return ResponseEntity.ok(ReviewGradingResponse.from(gradingReviewService.review(id, request.revision(),
                request.report(), request.transcript(), request.note())));
    }

    /** Asks the AI to draft a mark for a grading that waits for a person; the draft arrives as `aiDraft` once ready. */
    @PostMapping("/{id}/ai-draft")
    public ResponseEntity<ReviewGradingResponse> requestAiDraft(@PathVariable UUID id,
            @Valid @RequestBody RequestAiDraftRequest request) {
        return ResponseEntity
                .ok(ReviewGradingResponse.from(gradingReviewService.requestAiDraft(id, request.revision())));
    }

    @PostMapping("/{id}/correct")
    public ResponseEntity<ReviewGradingResponse> correct(@PathVariable UUID id,
            @Valid @RequestBody ReviewGradingRequest request) {
        return ResponseEntity.ok(ReviewGradingResponse
                .from(gradingReviewService.correct(id, request.revision(), request.report(), request.note())));
    }
}
