package com.englow3.blog.dto.projection;

import java.util.UUID;

public record SavedPostsFilter(UUID viewerId, int limit, int offset) {
}
