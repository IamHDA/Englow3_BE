package com.englow3.exam.controller;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import jakarta.validation.Valid;
import com.englow3.exam.dto.command.ConfigureIeltsScoresCommand;
import com.englow3.exam.dto.command.ImportIeltsScoresCommand;
import com.englow3.exam.dto.request.ConfigureIeltsScoresRequest;
import com.englow3.exam.dto.response.ScoreConversionResponse;
import com.englow3.exam.service.ScoreConfigurationService;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.security.Roles;
import lombok.RequiredArgsConstructor;

/** IELTS Listening and Reading bands from correct answers out of 40, as the TOEIC controller does for TOEIC. */
@RestController
@RequestMapping("/api/admin/exam-score-conversions/ielts")
@PreAuthorize(Roles.ADMIN_ONLY)
@RequiredArgsConstructor
public class IeltsScoreConfigurationController {
    private final ScoreConfigurationService service;

    @GetMapping
    public ResponseEntity<List<ScoreConversionResponse>> readIelts() {
        return ResponseEntity.ok(service.ielts().stream().map(ScoreConversionResponse::from).toList());
    }

    @PostMapping
    public ResponseEntity<List<ScoreConversionResponse>> configureIelts(
            @Valid @RequestBody ConfigureIeltsScoresRequest request) {
        return ResponseEntity.ok(service
                .configureIelts(new ConfigureIeltsScoresCommand(request.effectiveFrom(), request.sourceReference(),
                        request.rows().stream()
                                .map(r -> new ConfigureIeltsScoresCommand.Row(r.sectionType(), r.certificateVariant(),
                                        r.rawScoreFrom(), r.rawScoreTo(), r.convertedScore()))
                                .toList()))
                .stream().map(ScoreConversionResponse::from).toList());
    }

    /**
     * The same table as an .xlsx (first sheet) or UTF-8 .csv file with the columns sectionType, certificateVariant
     * (empty for Listening, ACADEMIC or GENERAL for Reading), rawScoreFrom, rawScoreTo and convertedScore. Refused with
     * IELTS_FILE_INVALID when a row cannot be read.
     */
    @PostMapping(path = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<List<ScoreConversionResponse>> importIeltsTable(@RequestPart("file") MultipartFile file,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate effectiveFrom,
            @RequestParam String sourceReference) {
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException unreadable) {
            throw new BadRequestException("IELTS_FILE_INVALID", "The uploaded file could not be read");
        }
        return ResponseEntity
                .ok(service
                        .importIeltsTable(new ImportIeltsScoresCommand(effectiveFrom, sourceReference,
                                file.getOriginalFilename(), content))
                        .stream().map(ScoreConversionResponse::from).toList());
    }
}
