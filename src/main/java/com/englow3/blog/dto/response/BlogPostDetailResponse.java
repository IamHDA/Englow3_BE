package com.englow3.blog.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.englow3.blog.dto.result.BlogPostDetailResult;

import io.swagger.v3.oas.annotations.media.Schema;

public record BlogPostDetailResponse(UUID id, String title, String body, List<BlogImageResponse> images,
        @Schema(nullable = true) BlogAuthorResponse author, List<BlogTagResponse> tags, String status, long version,
        long likeCount, long commentCount, boolean likedByMe, boolean canEdit, boolean canInteract, Instant createdAt,
        @Schema(nullable = true) Instant editedAt, @Schema(nullable = true) String moderationNote) {

    public static BlogPostDetailResponse from(BlogPostDetailResult result) {
        return new BlogPostDetailResponse(result.id(), result.title(), result.body(),
                result.images().stream().map(BlogImageResponse::from).toList(),
                BlogAuthorResponse.from(result.author()), result.tags().stream().map(BlogTagResponse::from).toList(),
                result.status().name(), result.version(), result.likeCount(), result.commentCount(), result.likedByMe(),
                result.canEdit(), result.canInteract(), result.createdAt(), result.editedAt(), result.moderationNote());
    }
}
