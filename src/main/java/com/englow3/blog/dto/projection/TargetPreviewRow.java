package com.englow3.blog.dto.projection;

import java.time.Instant;
import java.util.UUID;

import com.englow3.blog.entity.BlogTargetType;

public record TargetPreviewRow(BlogTargetType targetType, UUID id, UUID authorId, String title, String bodyHead,
        String status, Instant createdAt, UUID postId) {
}
