package com.englow3.blog.dto.projection;

import java.time.Instant;
import java.util.UUID;

public record RecommendationCandidate(UUID postId, Instant createdAt, long likeCount) {
}
