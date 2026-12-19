package com.englow3.dictation.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.englow3.dictation.dto.response.DictationMediaResponse;
import com.englow3.dictation.service.DictationMediaService;
import com.englow3.shared.security.Roles;

import lombok.RequiredArgsConstructor;
import java.io.IOException;

@RestController
@RequestMapping("/api/admin/dictation/media")
@PreAuthorize(Roles.BACK_OFFICE)
@RequiredArgsConstructor
class AdminDictationMediaController {
    private final DictationMediaService mediaService;

    @PostMapping(consumes = "multipart/form-data")
    ResponseEntity<DictationMediaResponse> upload(@RequestPart("file") MultipartFile file) throws IOException {
        try (var input = file.getInputStream()) {
            return ResponseEntity
                    .ok(DictationMediaResponse.from(mediaService.upload(input, file.getSize(), file.getContentType())));
        }
    }
}
