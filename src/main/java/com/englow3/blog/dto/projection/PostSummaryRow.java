package com.englow3.blog.dto.projection;

import java.time.Instant;
import java.util.UUID;

import com.englow3.blog.entity.BlogPostStatus;

public record PostSummaryRow(UUID id, UUID authorId, String title, BlogPostStatus status, String bodyHead,
        Instant createdAt, Instant editedAt, long likeCount, long commentCount, boolean likedByMe, boolean savedByMe) {
}
