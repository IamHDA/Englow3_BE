package com.englow3.friendship.dto.response;

import java.time.Instant;
import java.util.UUID;

import com.englow3.friendship.dto.result.WallProfileResult;

import io.swagger.v3.oas.annotations.media.Schema;

public record WallProfileResponse(UUID userId, String displayName, @Schema(nullable = true) String avatarUrl,
        @Schema(nullable = true) String bannerUrl, boolean staff, Instant joinedAt) {

    public static WallProfileResponse from(WallProfileResult result) {
        return new WallProfileResponse(result.userId(), result.displayName(), result.avatarUrl(), result.bannerUrl(),
                result.staff(), result.joinedAt());
    }
}
