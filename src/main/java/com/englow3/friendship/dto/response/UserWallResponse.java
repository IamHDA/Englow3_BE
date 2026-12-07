package com.englow3.friendship.dto.response;

import java.util.UUID;

import com.englow3.friendship.dto.result.UserWallResult;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * An account's wall in one answer: the viewer's {@code relationship} to it (as {@code /relationships/{userId}}), its
 * {@code friendCount} (as {@code /users/{userId}/count}; null where the relationship is {@code NOT_APPLICABLE}) and its
 * public {@code profile} (as {@code /api/user/{userId}/public-profile}).
 */
public record UserWallResponse(UUID userId, RelationshipResponse relationship,
        @Schema(nullable = true) Long friendCount, WallProfileResponse profile) {

    public static UserWallResponse from(UserWallResult result) {
        return new UserWallResponse(result.userId(), RelationshipResponse.from(result.relationship()),
                result.friendCount(), WallProfileResponse.from(result.profile()));
    }
}
