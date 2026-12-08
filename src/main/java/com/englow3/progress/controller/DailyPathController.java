package com.englow3.progress.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.englow3.progress.dto.response.DailyPathResponse;
import com.englow3.progress.service.DailyPathService;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/daily-path")
@RequiredArgsConstructor
public class DailyPathController {

    private final DailyPathService dailyPathService;

    @GetMapping
    public ResponseEntity<DailyPathResponse> dailyPath() {
        return ResponseEntity.ok(DailyPathResponse.from(dailyPathService.dailyPath()));
    }
}
