package com.englow3.blog.service;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.englow3.blog.dto.projection.PostSummaryRow;
import com.englow3.blog.dto.projection.PostTagRow;
import com.englow3.blog.dto.result.BlogAuthorResult;
import com.englow3.blog.dto.result.BlogPostSummaryResult;
import com.englow3.blog.dto.result.BlogTagResult;
import com.englow3.blog.helper.BlogMarkdown;
import com.englow3.blog.query.BlogPostListQuery;
import com.englow3.user.api.PublicProfileReader;
import com.englow3.user.api.PublicProfileReader.PublicProfile;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
class BlogPostSummaries {

    private final BlogPostListQuery listQuery;
    private final PublicProfileReader publicProfileReader;

    List<BlogPostSummaryResult> of(List<PostSummaryRow> rows) {
        // ------------- [1]. Tags and author profiles for every post on the page -------------
        Set<UUID> postIds = rows.stream().map(PostSummaryRow::id).collect(Collectors.toSet());
        Map<UUID, List<BlogTagResult>> tags = listQuery.tagsOf(postIds).stream()
                .collect(Collectors.groupingBy(PostTagRow::postId,
                        Collectors.mapping(row -> new BlogTagResult(row.kind(), row.value()), Collectors.toList())));
        Set<UUID> authorIds = rows.stream().map(PostSummaryRow::authorId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, PublicProfile> profiles = authorIds.isEmpty() ? Map.of() : publicProfileReader.profiles(authorIds);

        // ------------- [2]. One summary per post -------------
        return rows.stream()
                .map(row -> new BlogPostSummaryResult(row.id(), row.title(), BlogMarkdown.excerpt(row.bodyHead()),
                        authorOf(row.authorId(), profiles), row.status(),
                        sorted(tags.getOrDefault(row.id(), List.of())), row.likeCount(), row.commentCount(),
                        row.likedByMe(), row.savedByMe(), row.createdAt(), row.editedAt()))
                .toList();
    }

    static BlogAuthorResult authorOf(UUID authorId, Map<UUID, PublicProfile> profiles) {
        PublicProfile profile = authorId == null ? null : profiles.get(authorId);
        return profile == null ? null : new BlogAuthorResult(profile.id(), profile.displayName(), profile.avatarUrl());
    }

    static List<BlogTagResult> sorted(List<BlogTagResult> tags) {
        return tags.stream().sorted(BlogTagResult.DISPLAY_ORDER).toList();
    }
}
