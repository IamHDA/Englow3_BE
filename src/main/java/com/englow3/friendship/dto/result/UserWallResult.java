package com.englow3.friendship.dto.result;

import java.util.UUID;

public record UserWallResult(UUID userId, RelationshipResult relationship, Long friendCount,
        WallProfileResult profile) {
}
