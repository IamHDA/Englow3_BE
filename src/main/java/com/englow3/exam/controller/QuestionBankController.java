package com.englow3.exam.controller;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.englow3.exam.dto.command.SearchQuestionBankCommand;
import com.englow3.exam.dto.request.SearchQuestionBankRequest;
import com.englow3.exam.dto.response.QuestionBankItemResponse;
import com.englow3.exam.service.QuestionBankService;
import com.englow3.shared.page.PageResponse;

import jakarta.validation.Valid;
import com.englow3.shared.page.StablePage;
import com.englow3.shared.security.Roles;

@RestController
@RequestMapping("/api/admin/question-bank")
@PreAuthorize(Roles.ADMIN_ONLY)
class QuestionBankController {

    private final QuestionBankService questionBankService;

    QuestionBankController(QuestionBankService questionBankService) {
        this.questionBankService = questionBankService;
    }

    @GetMapping
    ResponseEntity<PageResponse<QuestionBankItemResponse>> search(@Valid SearchQuestionBankRequest request,
            @PageableDefault(size = 20, sort = "orderNo", direction = Sort.Direction.ASC) Pageable pageable) {
        SearchQuestionBankCommand command = new SearchQuestionBankCommand(request.skillType(),
                request.difficultyLevel(), request.keyword());

        return ResponseEntity.ok(PageResponse.from(questionBankService
                .searchQuestionBank(command, StablePage.of(pageable)).map(QuestionBankItemResponse::from)));
    }
}
