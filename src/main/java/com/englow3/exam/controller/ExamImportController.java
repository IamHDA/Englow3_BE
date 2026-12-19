package com.englow3.exam.controller;

import java.util.UUID;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import com.englow3.exam.dto.command.SaveAuthoringCommand;
import com.englow3.exam.dto.request.SaveAuthoringRequest;
import com.englow3.exam.dto.request.ExamMediaUploadRequest;
import com.englow3.exam.dto.request.CompleteExamMediaUploadRequest;
import com.englow3.exam.dto.response.ExamMediaTicketResponse;
import com.englow3.exam.dto.response.UploadedExamMediaResponse;
import com.englow3.exam.service.AdminExamService;
import com.englow3.exam.service.ExamMediaUploadService;
import com.englow3.shared.security.Roles;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/admin/exams")
@PreAuthorize(Roles.BACK_OFFICE)
@RequiredArgsConstructor
public class ExamImportController {
    private final AdminExamService exams;
    private final ExamMediaUploadService media;

    @PostMapping("/authoring/validate")
    public ResponseEntity<Void> validate(@Valid @RequestBody SaveAuthoringRequest request) {
        exams.validateAuthoring(SaveAuthoringCommand.of(null, request));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/media/uploads")
    public ResponseEntity<ExamMediaTicketResponse> ticket(@PathVariable UUID id,
            @Valid @RequestBody ExamMediaUploadRequest request) {
        var result = media.ticket(id, request.contentType(), request.contentLength());
        return ResponseEntity.ok(new ExamMediaTicketResponse(result.objectKey(), result.uploadUrl()));
    }

    @PostMapping("/{id}/media/uploads/complete")
    public ResponseEntity<UploadedExamMediaResponse> complete(@PathVariable UUID id,
            @Valid @RequestBody CompleteExamMediaUploadRequest request) {
        var result = media.complete(id, request.objectKey());
        return ResponseEntity.ok(new UploadedExamMediaResponse(result.objectKey(), result.mediaUrl()));
    }
}
