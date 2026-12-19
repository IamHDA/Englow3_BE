package com.englow3.friendship.dto.response;

import java.util.UUID;

import com.englow3.friendship.dto.result.UserWallResult;

import io.swagger.v3.oas.annotations.media.Schema;

public record UserWallResponse(UUID userId, RelationshipResponse relationship,
        @Schema(nullable = true) Long friendCount, WallProfileResponse profile) {

    public static UserWallResponse from(UserWallResult result) {
        return new UserWallResponse(result.userId(), RelationshipResponse.from(result.relationship()),
                result.friendCount(), WallProfileResponse.from(result.profile()));
    }
}
