package com.englow3.blog.dto.projection;

import java.util.UUID;

/**
 * Whose recommendations are being made, for {@code BlogRecommendationQuery}: posts that are published and that
 * {@code viewerId} may read, did not write and has not saved.
 */
public record RecommendationFilter(UUID viewerId) {
}
