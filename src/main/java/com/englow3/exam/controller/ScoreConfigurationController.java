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
import com.englow3.exam.dto.command.ConfigureToeicScoresCommand;
import com.englow3.exam.dto.command.ImportToeicScoresCommand;
import com.englow3.exam.dto.request.ConfigureToeicScoresRequest;
import com.englow3.exam.dto.response.ScoreConversionResponse;
import com.englow3.exam.service.ScoreConfigurationService;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.security.Roles;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/admin/exam-score-conversions/toeic")
@PreAuthorize(Roles.ADMIN_ONLY)
@RequiredArgsConstructor
public class ScoreConfigurationController {
    private final ScoreConfigurationService service;

    @GetMapping
    public ResponseEntity<List<ScoreConversionResponse>> read() {
        return ResponseEntity.ok(service.toeic().stream().map(ScoreConversionResponse::from).toList());
    }

    @PostMapping
    public ResponseEntity<List<ScoreConversionResponse>> configure(
            @Valid @RequestBody ConfigureToeicScoresRequest request) {
        return ResponseEntity.ok(service
                .configure(new ConfigureToeicScoresCommand(request.effectiveFrom(), request.sourceReference(),
                        request.rows().stream()
                                .map(r -> new ConfigureToeicScoresCommand.Row(r.sectionType(), r.rawScoreFrom(),
                                        r.rawScoreTo(), r.convertedScore()))
                                .toList()))
                .stream().map(ScoreConversionResponse::from).toList());
    }

    /**
     * The same table as an .xlsx (first sheet) or UTF-8 .csv file with the columns sectionType, rawScoreFrom,
     * rawScoreTo and convertedScore. Refused with TOEIC_FILE_INVALID when a row cannot be read.
     */
    @PostMapping(path = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<List<ScoreConversionResponse>> importTable(@RequestPart("file") MultipartFile file,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate effectiveFrom,
            @RequestParam String sourceReference) {
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException unreadable) {
            throw new BadRequestException("TOEIC_FILE_INVALID", "The uploaded file could not be read");
        }
        return ResponseEntity
                .ok(service
                        .importTable(new ImportToeicScoresCommand(effectiveFrom, sourceReference,
                                file.getOriginalFilename(), content))
                        .stream().map(ScoreConversionResponse::from).toList());
    }
}
