package com.englow3.exam.controller;

import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import com.englow3.exam.dto.request.SaveExamDraftRequest;
import com.englow3.exam.dto.request.SubmitExamAttemptRequest;
import com.englow3.exam.dto.result.SectionSittingResult;
import com.englow3.exam.service.ExamSectionService;
import com.englow3.exam.service.ExamRecordingService;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/exam-attempts/{id}")
@RequiredArgsConstructor
public class ExamSectionController {
    private final ExamSectionService service;
    private final ExamRecordingService recordings;

    @GetMapping("/sections")
    public ResponseEntity<SectionSittingResult> inspect(@PathVariable UUID id) {
        return ResponseEntity.ok(service.inspect(id));
    }

    @PostMapping("/sections/{type}/open")
    public ResponseEntity<SectionSittingResult> open(@PathVariable UUID id, @PathVariable String type) {
        return ResponseEntity.ok(service.open(id, type));
    }

    @PutMapping("/sections/{type}/draft")
    public ResponseEntity<SectionSittingResult> save(@PathVariable UUID id, @PathVariable String type,
            @Valid @RequestBody SaveExamDraftRequest body) {
        return ResponseEntity.ok(service.save(id, type, body.version(), body.toCommand(id).answers()));
    }

    @PostMapping("/sections/{type}/submit")
    public ResponseEntity<SectionSittingResult> submit(@PathVariable UUID id, @PathVariable String type,
            @Valid @RequestBody SubmitExamAttemptRequest body) {
        return ResponseEntity.ok(service.submit(id, type, body.toCommand(id).answers()));
    }

    @PostMapping("/sections/{type}/skip")
    public ResponseEntity<SectionSittingResult> skip(@PathVariable UUID id, @PathVariable String type) {
        return ResponseEntity.ok(service.skip(id, type));
    }

    public record UploadRequest(@NotNull UUID questionId, @Min(32044) @Max(10485760) long contentLength) {
    }

    @PostMapping("/recordings")
    public ResponseEntity<ExamRecordingService.Upload> upload(@PathVariable UUID id,
            @Valid @RequestBody UploadRequest body) {
        return ResponseEntity.ok(recordings.ticket(id, body.questionId(), body.contentLength()));
    }

    @PostMapping("/recordings/{uploadId}/seal")
    public ResponseEntity<Void> seal(@PathVariable UUID id, @PathVariable UUID uploadId) {
        recordings.seal(id, uploadId);
        return ResponseEntity.noContent().build();
    }
}
