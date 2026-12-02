package com.englow3.quiz.controller;

import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.englow3.quiz.dto.response.QuizAttemptHistoryResponse;
import com.englow3.quiz.dto.response.QuizAttemptResponse;
import com.englow3.quiz.dto.response.QuizSummaryResponse;
import com.englow3.quiz.dto.result.QuizAttemptResult;
import com.englow3.quiz.service.QuizService;
import com.englow3.quiz.service.QuizAttemptService;
import com.englow3.shared.page.PageResponse;

import lombok.RequiredArgsConstructor;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import com.englow3.shared.page.StablePage;

@RestController
@RequestMapping("/api/quizzes")
@RequiredArgsConstructor
class QuizController {

    private final QuizService quizService;
    private final QuizAttemptService quizAttemptService;

    @GetMapping
    ResponseEntity<PageResponse<QuizSummaryResponse>> search(@RequestParam(required = false) String category,
            @RequestParam(required = false) String title,
            @PageableDefault(size = 20, sort = "title", direction = Sort.Direction.ASC) Pageable pageable) {
        return ResponseEntity.ok(PageResponse.from(
                quizService.searchPublished(category, title, StablePage.of(pageable)).map(QuizSummaryResponse::from)));
    }

    @GetMapping("/{id}")
    ResponseEntity<QuizSummaryResponse> publishedQuiz(@PathVariable UUID id) {
        return ResponseEntity.ok(QuizSummaryResponse.from(quizService.publishedQuiz(id)));
    }

    @GetMapping("/{id}/attempts")
    ResponseEntity<PageResponse<QuizAttemptHistoryResponse>> attemptHistory(@PathVariable UUID id,
            @PageableDefault(size = 10) Pageable pageable) {
        return ResponseEntity.ok(PageResponse
                .from(quizAttemptService.historyForQuiz(id, pageable).map(QuizAttemptHistoryResponse::from)));
    }

    /** 201 for a new attempt, 200 for one that was already open - same convention as an exam. */
    @PostMapping("/{id}/attempts")
    @ApiResponse(responseCode = "200", description = "Existing attempt resumed")
    @ApiResponse(responseCode = "201", description = "New attempt created")
    ResponseEntity<QuizAttemptResponse> startAttempt(@PathVariable UUID id) {
        QuizAttemptResult result;
        try {
            result = quizAttemptService.start(id);
        } catch (DataIntegrityViolationException raced) {
            // Two starts at once - a double click, a second tab - both found nothing open and both inserted; the
            // partial unique index let one through. The loser asks again, in a fresh transaction, and is handed the
            // attempt the winner opened rather than a conflict.
            result = quizAttemptService.start(id);
        }
        return ResponseEntity.status(result.resumed() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(QuizAttemptResponse.from(result));
    }
}
