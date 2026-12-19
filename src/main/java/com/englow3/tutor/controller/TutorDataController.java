package com.englow3.tutor.controller;

import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.englow3.tutor.dto.result.TutorDataPageResult;
import com.englow3.tutor.service.TutorDataService;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/tutor/data")
@RequiredArgsConstructor
public class TutorDataController {
    private final TutorDataService service;

    @GetMapping("/export")
    public ResponseEntity<TutorDataPageResult> export(@RequestParam String kind,
            @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok(service.export(kind, page));
    }

    @DeleteMapping
    public ResponseEntity<Void> purge() {
        service.purge();
        return ResponseEntity.accepted().build();
    }

    @DeleteMapping("/conversations/{id}")
    public ResponseEntity<Void> purgeConversation(@PathVariable UUID id) {
        service.purgeConversation(id);
        return ResponseEntity.noContent().build();
    }
}
