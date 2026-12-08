package com.englow3.blog.dto.result;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.englow3.blog.entity.BlogReportReason;
import com.englow3.blog.entity.BlogTargetType;

public record ModerationQueueItemResult(BlogTargetType targetType, UUID targetId, String title, String excerpt,
        BlogAuthorResult author, String targetStatus, long openReports, List<BlogReportReason> reasons,
        Instant firstReportedAt, Instant lastReportedAt) {
}
