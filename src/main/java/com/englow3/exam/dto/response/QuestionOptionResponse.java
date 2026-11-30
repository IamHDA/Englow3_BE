package com.englow3.exam.dto.response;

import java.util.UUID;

import com.englow3.exam.dto.result.QuestionOptionResult;
import io.swagger.v3.oas.annotations.media.Schema;

/** The question bank's answer-key option. */
public record QuestionOptionResponse(UUID id, String content, int orderNo, boolean correct,
        @Schema(nullable = true) String explanation) {

    public static QuestionOptionResponse from(QuestionOptionResult result) {
        return new QuestionOptionResponse(result.id(), result.content(), result.orderNo(), result.correct(),
                result.explanation());
    }
}
