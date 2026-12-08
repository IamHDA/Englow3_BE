package com.englow3.user.dto.result;

import java.time.Instant;
import java.util.UUID;

public record PublicProfileResult(UUID userId, String displayName, String avatarUrl, String bannerUrl, boolean staff,
        Instant joinedAt) {
}
