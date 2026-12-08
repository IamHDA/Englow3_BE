package com.englow3.blog.dto.result;

import java.util.UUID;

public record BlogAuthorResult(UUID userId, String displayName, String avatarUrl) {
}
