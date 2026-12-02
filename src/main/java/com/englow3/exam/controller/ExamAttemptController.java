package com.englow3.exam.controller;

import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.englow3.exam.dto.request.RecordingTicketRequest;
import com.englow3.exam.dto.request.SaveExamDraftRequest;
import com.englow3.exam.dto.request.SubmitExamAttemptRequest;
import com.englow3.exam.dto.response.ExamAttemptResponse;
import com.englow3.exam.dto.response.ExamDraftResponse;
import com.englow3.exam.dto.response.LearnerExamPaperResponse;
import com.englow3.exam.dto.response.RecordingTicketResponse;
import com.englow3.exam.dto.response.SectionSittingResponse;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.service.ExamAttemptSectionService;
import com.englow3.exam.service.ExamAttemptService;
import com.englow3.exam.service.ExamRecordingService;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.page.PageResponse;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/exam-attempts")
public class ExamAttemptController {

    private final ExamAttemptService examAttemptService;
    private final ExamAttemptSectionService sectionService;
    private final ExamRecordingService recordingService;

    public ExamAttemptController(ExamAttemptService examAttemptService, ExamAttemptSectionService sectionService,
            ExamRecordingService recordingService) {
        this.examAttemptService = examAttemptService;
        this.sectionService = sectionService;
        this.recordingService = recordingService;
    }

    /** The learner's own history, newest first. No review data - that is the result endpoint's job. */
    @GetMapping
    public ResponseEntity<PageResponse<ExamAttemptResponse>> history(@PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity
                .ok(PageResponse.from(examAttemptService.attemptHistory(pageable).map(ExamAttemptResponse::from)));
    }

    @GetMapping("/{id}/paper")
    public ResponseEntity<LearnerExamPaperResponse> getPaper(@PathVariable UUID id) {
        return ResponseEntity.ok(LearnerExamPaperResponse.from(examAttemptService.paperForAttempt(id)));
    }

    @GetMapping("/{id}/draft")
    public ResponseEntity<ExamDraftResponse> draft(@PathVariable UUID id) {
        return ResponseEntity.ok(ExamDraftResponse.from(examAttemptService.draft(id)));
    }

    /** The whole draft of a single sitting; an attempt with section clocks saves one section at a time instead. */
    @PutMapping("/{id}/draft")
    public ResponseEntity<ExamDraftResponse> saveDraft(@PathVariable UUID id,
            @Valid @RequestBody SaveExamDraftRequest request) {
        return ResponseEntity.ok(ExamDraftResponse.from(examAttemptService.saveDraft(request.toCommand(id))));
    }

    /** The browser is still on this full sitting; a sitting it stops reporting on is ended after a grace period. */
    @PostMapping("/{id}/heartbeat")
    public ResponseEntity<HeartbeatResponse> heartbeat(@PathVariable UUID id) {
        return ResponseEntity.ok(new HeartbeatResponse(examAttemptService.heartbeat(id)));
    }

    /** Whether the sitting is still open. */
    public record HeartbeatResponse(boolean open) {
    }

    @PostMapping("/{id}/submit")
    public ResponseEntity<ExamAttemptResponse> submit(@PathVariable UUID id,
            @Valid @RequestBody SubmitExamAttemptRequest request) {
        return ResponseEntity.ok(ExamAttemptResponse.from(examAttemptService.submit(request.toCommand(id))));
    }

    /**
     * Where the attempt stands: its sections and their clocks, the saved draft and what has been marked. A read only; a
     * section whose clock ran out is handed in by the sweep.
     */
    @GetMapping("/{id}/sections")
    public ResponseEntity<SectionSittingResponse> sitting(@PathVariable UUID id) {
        return ResponseEntity.ok(SectionSittingResponse.from(sectionService.inspect(id)));
    }

    /** Starts the clock of one section of an attempt over a paper with a submission window. */
    @PostMapping("/{id}/sections/{sectionType}/open")
    public ResponseEntity<SectionSittingResponse> openSection(@PathVariable UUID id, @PathVariable String sectionType) {
        return ResponseEntity.ok(SectionSittingResponse.from(sectionService.openSection(id, sectionType(sectionType))));
    }

    /** The answers of this section only, replacing its earlier draft; other sections' drafts are kept. */
    @PutMapping("/{id}/sections/{sectionType}/draft")
    public ResponseEntity<SectionSittingResponse> saveSectionDraft(@PathVariable UUID id,
            @PathVariable String sectionType, @Valid @RequestBody SaveExamDraftRequest request) {
        return ResponseEntity.ok(
                SectionSittingResponse.from(sectionService.saveDraft(request.toCommand(id), sectionType(sectionType))));
    }

    /** The answers of this section only; the attempt is scored once every required section is in. */
    @PostMapping("/{id}/sections/{sectionType}/submit")
    public ResponseEntity<SectionSittingResponse> submitSection(@PathVariable UUID id, @PathVariable String sectionType,
            @Valid @RequestBody SubmitExamAttemptRequest request) {
        return ResponseEntity.ok(SectionSittingResponse
                .from(sectionService.submitSection(request.toCommand(id), sectionType(sectionType))));
    }

    @PostMapping("/{id}/sections/{sectionType}/skip")
    public ResponseEntity<SectionSittingResponse> skipSection(@PathVariable UUID id, @PathVariable String sectionType) {
        return ResponseEntity.ok(SectionSittingResponse.from(sectionService.skipSection(id, sectionType(sectionType))));
    }

    /** PUT the WAV recording to the returned URL, then seal it; the section hand-in seals it too if still unsealed. */
    @PostMapping("/{id}/recordings")
    public ResponseEntity<RecordingTicketResponse> recordingTicket(@PathVariable UUID id,
            @Valid @RequestBody RecordingTicketRequest request) {
        return ResponseEntity.ok(RecordingTicketResponse
                .from(recordingService.issueTicket(id, request.questionId(), request.contentLength())));
    }

    @PostMapping("/{id}/recordings/{uploadId}/seal")
    public ResponseEntity<Void> sealRecording(@PathVariable UUID id, @PathVariable UUID uploadId) {
        recordingService.seal(id, uploadId);
        return ResponseEntity.noContent().build();
    }

    private static SectionType sectionType(String value) {
        try {
            return SectionType.valueOf(value);
        } catch (IllegalArgumentException unknown) {
            throw new BadRequestException("SECTION_INVALID", "Unknown section type");
        }
    }

    @GetMapping("/{id}/result")
    public ResponseEntity<ExamAttemptResponse> result(@PathVariable UUID id) {
        return ResponseEntity.ok(ExamAttemptResponse.from(examAttemptService.result(id)));
    }
}
