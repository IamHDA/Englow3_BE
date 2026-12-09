package com.englow3.exam.controller;

import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.englow3.exam.dto.command.ApproveExamCommand;
import com.englow3.exam.dto.command.ArchiveExamCommand;
import com.englow3.exam.dto.command.PublishExamCommand;
import com.englow3.exam.dto.command.RejectExamCommand;
import com.englow3.exam.dto.command.SaveAuthoringCommand;
import com.englow3.exam.dto.command.SearchExamCommand;
import com.englow3.exam.dto.command.SubmitExamForReviewCommand;
import com.englow3.exam.dto.request.RejectExamRequest;
import com.englow3.exam.dto.request.SaveAuthoringRequest;
import com.englow3.exam.dto.request.SearchExamRequest;
import com.englow3.exam.dto.response.AuthoringResponse;
import com.englow3.exam.dto.response.ExamListItemResponse;
import com.englow3.exam.dto.response.ExamMediaResponse;
import com.englow3.exam.dto.response.ExamResponse;
import com.englow3.exam.service.AdminExamService;
import com.englow3.exam.service.ExamContentService;
import com.englow3.exam.service.ExamReviewService;
import com.englow3.shared.page.PageResponse;

import jakarta.validation.Valid;
import com.englow3.shared.page.StablePage;
import com.englow3.shared.security.Roles;

@RestController
@RequestMapping("/api/admin/exams")
@PreAuthorize(Roles.BACK_OFFICE)
class AdminExamController {

    private final AdminExamService adminExamService;
    private final ExamReviewService examReviewService;
    private final ExamContentService examContentService;

    AdminExamController(AdminExamService adminExamService, ExamReviewService examReviewService,
            ExamContentService examContentService) {
        this.adminExamService = adminExamService;
        this.examReviewService = examReviewService;
        this.examContentService = examContentService;
    }

    @GetMapping
    ResponseEntity<PageResponse<ExamListItemResponse>> search(@Valid SearchExamRequest request,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        SearchExamCommand command = new SearchExamCommand(request.status(), request.examType(), request.title());

        return ResponseEntity.ok(PageResponse.from(adminExamService
                .search(command, StablePage.of(pageable, StablePage.byTitleNaturally("e", Sort.Direction.ASC)))
                .map(ExamListItemResponse::from)));
    }

    @PostMapping("/{id}/submit-for-review")
    ResponseEntity<ExamResponse> submitForReview(@PathVariable UUID id) {
        adminExamService.requireAuthoringAccess(id);
        return ResponseEntity
                .ok(ExamResponse.from(examReviewService.submitForReview(new SubmitExamForReviewCommand(id))));
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize(Roles.ADMIN_ONLY)
    ResponseEntity<ExamResponse> approve(@PathVariable UUID id) {
        return ResponseEntity.ok(ExamResponse.from(examReviewService.approve(new ApproveExamCommand(id))));
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize(Roles.ADMIN_ONLY)
    ResponseEntity<ExamResponse> reject(@PathVariable UUID id, @Valid @RequestBody RejectExamRequest request) {
        return ResponseEntity
                .ok(ExamResponse.from(examReviewService.reject(new RejectExamCommand(id, request.note()))));
    }

    @PostMapping(path = "/{id}/media", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<ExamMediaResponse> uploadMedia(@PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        return ResponseEntity.ok(ExamMediaResponse.from(examContentService.uploadMedia(id, file)));
    }

    @PostMapping("/{id}/publish")
    @PreAuthorize(Roles.ADMIN_ONLY)
    ResponseEntity<ExamResponse> publish(@PathVariable UUID id) {
        return ResponseEntity.ok(ExamResponse.from(examReviewService.publish(new PublishExamCommand(id))));
    }

    @PostMapping("/{id}/restore")
    @PreAuthorize(Roles.ADMIN_ONLY)
    ResponseEntity<ExamResponse> restore(@PathVariable UUID id) {
        return ResponseEntity.ok(ExamResponse.from(examReviewService.restore(id)));
    }

    @PostMapping("/{id}/archive")
    @PreAuthorize(Roles.ADMIN_ONLY)
    ResponseEntity<ExamResponse> archive(@PathVariable UUID id) {
        return ResponseEntity.ok(ExamResponse.from(examReviewService.archive(new ArchiveExamCommand(id))));
    }

    @GetMapping("/{id}/authoring")
    ResponseEntity<AuthoringResponse> authoring(@PathVariable UUID id) {
        return ResponseEntity.ok(AuthoringResponse.from(adminExamService.authoringDetail(id)));
    }

    @PostMapping("/authoring")
    ResponseEntity<AuthoringResponse> createAuthoring(@Valid @RequestBody SaveAuthoringRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(AuthoringResponse.from(adminExamService.saveAuthoring(authoringCommand(null, r))));
    }

    @PutMapping("/{id}/authoring")
    ResponseEntity<AuthoringResponse> updateAuthoring(@PathVariable UUID id,
            @Valid @RequestBody SaveAuthoringRequest r) {
        return ResponseEntity.ok(AuthoringResponse.from(adminExamService.saveAuthoring(authoringCommand(id, r))));
    }

    private SaveAuthoringCommand authoringCommand(UUID id, SaveAuthoringRequest r) {
        return SaveAuthoringCommand.of(id, r);
    }
}
