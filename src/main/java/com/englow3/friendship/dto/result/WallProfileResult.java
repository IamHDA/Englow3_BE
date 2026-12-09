package com.englow3.friendship.dto.result;

import java.time.Instant;
import java.util.UUID;

public record WallProfileResult(UUID userId, String displayName, String avatarUrl, String bannerUrl, boolean staff,
        Instant joinedAt) {
}
