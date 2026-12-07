package com.englow3.friendship.dto.response;

import java.time.Instant;
import java.util.UUID;

import com.englow3.friendship.dto.result.WallProfileResult;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The basics shown on an account's wall, the same as {@code GET /api/user/{userId}/public-profile}. {@code staff} is
 * true for a STAFF or ADMIN account, which has a wall but no friend actions.
 */
public record WallProfileResponse(UUID userId, String displayName, @Schema(nullable = true) String avatarUrl,
        @Schema(nullable = true) String bannerUrl, boolean staff, Instant joinedAt) {

    public static WallProfileResponse from(WallProfileResult result) {
        return new WallProfileResponse(result.userId(), result.displayName(), result.avatarUrl(), result.bannerUrl(),
                result.staff(), result.joinedAt());
    }
}
