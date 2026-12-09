package com.englow3.blog.dto.result;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.englow3.blog.entity.BlogPostStatus;

public record BlogPostSummaryResult(UUID id, String title, String excerpt, BlogAuthorResult author,
        BlogPostStatus status, List<BlogTagResult> tags, long likeCount, long commentCount, boolean likedByMe,
        boolean savedByMe, Instant createdAt, Instant editedAt) {
}
