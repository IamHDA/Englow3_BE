package com.englow3.roadmap.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.englow3.roadmap.dto.response.LevelCheckResponse;
import com.englow3.roadmap.dto.response.StartedLevelCheckResponse;
import com.englow3.roadmap.service.LevelCheckService;

import lombok.RequiredArgsConstructor;

/**
 * The learner's level check. It is an attempt of the LEVEL_CHECK exam paper: this opens it, and the sections are sat,
 * Speaking skipped, through the exam endpoints.
 */
@RestController
@RequestMapping("/api/roadmap/level-checks")
@RequiredArgsConstructor
public class LevelCheckController {

    private final LevelCheckService levelCheckService;

    @PostMapping
    public ResponseEntity<StartedLevelCheckResponse> start() {
        return ResponseEntity.ok(StartedLevelCheckResponse.from(levelCheckService.start()));
    }

    /** 204 when the learner has never started one. */
    @GetMapping("/latest")
    public ResponseEntity<LevelCheckResponse> latest() {
        return levelCheckService.latest().map(LevelCheckResponse::from).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }
}
