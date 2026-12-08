package com.englow3.flashcard.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.englow3.flashcard.dto.response.FlashcardMediaResponse;
import com.englow3.flashcard.service.FlashcardMediaService;

import lombok.RequiredArgsConstructor;
import java.io.IOException;

@RestController
@RequestMapping("/api/admin/flashcards/media")
@PreAuthorize("hasAnyRole('ADMIN','STAFF')")
@RequiredArgsConstructor
class AdminFlashcardMediaController {
    private final FlashcardMediaService mediaService;

    @PostMapping(consumes = "multipart/form-data")
    ResponseEntity<FlashcardMediaResponse> upload(@RequestPart("file") MultipartFile file) throws IOException {
        try (var input = file.getInputStream()) {
            return ResponseEntity
                    .ok(FlashcardMediaResponse.from(mediaService.upload(input, file.getSize(), file.getContentType())));
        }
    }
}
