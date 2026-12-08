package com.englow3.blog.dto.result;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.englow3.blog.entity.BlogReportReason;
import com.englow3.blog.entity.BlogReportStatus;
import com.englow3.blog.entity.BlogTargetType;

public record ModerationTargetResult(BlogTargetType targetType, UUID targetId, String targetStatus, Content content,
        BlogAuthorResult author, List<Report> reports) {

    public record Content(String title, String body, List<BlogImageResult> images, List<BlogTagResult> tags,
            UUID postId, Instant createdAt) {
    }

    public record Report(UUID id, BlogAuthorResult reporter, BlogReportReason reason, String detail,
            BlogReportStatus status, String resolutionNote, Instant createdAt, Instant resolvedAt) {
    }
}
