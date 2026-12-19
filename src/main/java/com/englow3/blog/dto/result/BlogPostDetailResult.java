package com.englow3.blog.dto.result;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.englow3.blog.entity.BlogPostStatus;

public record BlogPostDetailResult(UUID id, String title, String body, List<BlogImageResult> images,
        BlogAuthorResult author, List<BlogTagResult> tags, BlogPostStatus status, long version, long likeCount,
        long commentCount, boolean likedByMe, boolean canEdit, boolean canInteract, Instant createdAt, Instant editedAt,
        String moderationNote) {
}
