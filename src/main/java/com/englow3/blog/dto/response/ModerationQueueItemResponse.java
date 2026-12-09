package com.englow3.blog.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.englow3.blog.dto.result.ModerationQueueItemResult;
import com.englow3.blog.entity.BlogReportReason;

import io.swagger.v3.oas.annotations.media.Schema;

public record ModerationQueueItemResponse(String targetType, UUID targetId, @Schema(nullable = true) String title,
        @Schema(nullable = true) String excerpt, @Schema(nullable = true) BlogAuthorResponse author,
        String targetStatus, long openReports, List<String> reasons, Instant firstReportedAt, Instant lastReportedAt) {

    public static ModerationQueueItemResponse from(ModerationQueueItemResult result) {
        return new ModerationQueueItemResponse(result.targetType().name(), result.targetId(), result.title(),
                result.excerpt(), BlogAuthorResponse.from(result.author()), result.targetStatus(), result.openReports(),
                result.reasons().stream().map(BlogReportReason::name).toList(), result.firstReportedAt(),
                result.lastReportedAt());
    }
}
