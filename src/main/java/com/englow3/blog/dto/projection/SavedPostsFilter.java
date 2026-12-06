package com.englow3.blog.dto.projection;

import java.util.UUID;

/**
 * What the saved list asks of {@code BlogPostListQuery}: the posts {@code viewerId} saved, latest save first, that are
 * still published.
 */
public record SavedPostsFilter(UUID viewerId, int limit, int offset) {
}
