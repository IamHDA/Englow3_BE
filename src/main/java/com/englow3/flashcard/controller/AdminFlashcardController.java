package com.englow3.flashcard.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.englow3.flashcard.dto.command.AddFlashcardsCommand;
import com.englow3.flashcard.dto.command.CreateFlashcardSetCommand;
import com.englow3.flashcard.dto.command.SaveAuthoringCommand;
import com.englow3.flashcard.dto.request.RejectContentRequest;
import com.englow3.flashcard.dto.request.SaveAuthoringRequest;
import com.englow3.flashcard.dto.response.AuthoringResponse;
import com.englow3.flashcard.dto.response.ContentReviewResponse;
import com.englow3.flashcard.dto.result.FlashcardImportResult;
import com.englow3.flashcard.entity.FlashcardSetStatus;
import com.englow3.flashcard.service.AdminFlashcardService;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.page.PageResponse;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import com.englow3.shared.page.StablePage;
import com.englow3.shared.security.Roles;
import org.springframework.web.bind.annotation.PutMapping;

@RestController
@RequestMapping("/api/admin/flashcards")
@PreAuthorize(Roles.BACK_OFFICE)
@RequiredArgsConstructor
class AdminFlashcardController {

    private final AdminFlashcardService adminFlashcardService;

    @GetMapping("/sets")
    ResponseEntity<PageResponse<ContentReviewResponse>> search(
            @RequestParam(required = false) FlashcardSetStatus status, @RequestParam(required = false) String title,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return ResponseEntity.ok(PageResponse
                .from(adminFlashcardService.searchForAuthoring(status, title, StablePage.of(pageable, Sort.by("name")))
                        .map(ContentReviewResponse::from)));
    }

    @PostMapping(path = "/import/validate", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<FlashcardImportResult> validateImport(@RequestPart("file") MultipartFile file) {
        return ResponseEntity.ok(adminFlashcardService.validateImport(read(file)));
    }

    @PostMapping(path = "/sets/{id}/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<FlashcardImportResult> importCards(@PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        return ResponseEntity.ok(adminFlashcardService.importCards(id, read(file)));
    }

    private static String read(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("FLASHCARD_IMPORT_EMPTY", "No file was uploaded");
        }
        try {
            return new String(file.getBytes(), StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            throw new BadRequestException("FLASHCARD_IMPORT_EMPTY", "The uploaded file could not be read");
        }
    }

    @PostMapping("/sets/{id}/submit-for-review")
    ResponseEntity<ContentReviewResponse> submitForReview(@PathVariable UUID id) {
        return ResponseEntity.ok(ContentReviewResponse.from(adminFlashcardService.submitForReview(id)));
    }

    @PostMapping("/sets/{id}/approve")
    @PreAuthorize(Roles.ADMIN_ONLY)
    ResponseEntity<ContentReviewResponse> approve(@PathVariable UUID id) {
        return ResponseEntity.ok(ContentReviewResponse.from(adminFlashcardService.approve(id)));
    }

    @PostMapping("/sets/{id}/reject")
    @PreAuthorize(Roles.ADMIN_ONLY)
    ResponseEntity<ContentReviewResponse> reject(@PathVariable UUID id,
            @Valid @RequestBody RejectContentRequest request) {
        return ResponseEntity.ok(ContentReviewResponse.from(adminFlashcardService.reject(id, request.note())));
    }

    @PostMapping("/sets/{id}/publish")
    @PreAuthorize(Roles.ADMIN_ONLY)
    ResponseEntity<ContentReviewResponse> publish(@PathVariable UUID id) {
        return ResponseEntity.ok(ContentReviewResponse.from(adminFlashcardService.publish(id)));
    }

    @PostMapping("/sets/{id}/restore")
    @PreAuthorize(Roles.ADMIN_ONLY)
    ResponseEntity<ContentReviewResponse> restore(@PathVariable UUID id) {
        return ResponseEntity.ok(ContentReviewResponse.from(adminFlashcardService.restore(id)));
    }

    @PostMapping("/sets/{id}/archive")
    @PreAuthorize(Roles.ADMIN_ONLY)
    ResponseEntity<ContentReviewResponse> archive(@PathVariable UUID id) {
        return ResponseEntity.ok(ContentReviewResponse.from(adminFlashcardService.archive(id)));
    }

    @GetMapping("/sets/{id}/authoring")
    ResponseEntity<AuthoringResponse> authoring(@PathVariable UUID id) {
        return ResponseEntity.ok(AuthoringResponse.from(adminFlashcardService.authoringDetail(id)));
    }

    @PostMapping("/sets/authoring")
    ResponseEntity<AuthoringResponse> createAuthoring(@Valid @RequestBody SaveAuthoringRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(AuthoringResponse.from(adminFlashcardService.saveAuthoring(authoringCommand(null, request))));
    }

    @PutMapping("/sets/{id}/authoring")
    ResponseEntity<AuthoringResponse> updateAuthoring(@PathVariable UUID id,
            @Valid @RequestBody SaveAuthoringRequest request) {
        return ResponseEntity
                .ok(AuthoringResponse.from(adminFlashcardService.saveAuthoring(authoringCommand(id, request))));
    }

    private SaveAuthoringCommand authoringCommand(UUID id, SaveAuthoringRequest r) {
        var m = r.metadata();
        return new SaveAuthoringCommand(id, r.version(),
                new CreateFlashcardSetCommand(m.slug(), m.name(), m.description(), m.topic(), m.targetLevel()),
                r.content().cards().stream()
                        .map(c -> new AddFlashcardsCommand.NewCard(c.lemma(), c.partOfSpeech(), c.senseLabel(),
                                c.ipaUs(), c.ipaUk(), c.audioUsObjectKey(), c.audioUkObjectKey(), c.definitionEn(),
                                c.definitionVi(), c.exampleSentence(), c.exampleTranslationVi(), c.mnemonicTipVi(),
                                c.cefrLevel()))
                        .toList());
    }
}
