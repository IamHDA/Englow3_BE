package com.englow3.friendship.dto.result;

import java.time.Instant;
import java.util.UUID;

import com.englow3.friendship.entity.FriendshipStatus;

public record FriendRequestResult(UUID requestId, UUID userId, String displayName, String avatarUrl,
        FriendshipStatus status, Instant requestedAt, Instant acceptedAt) {
}
