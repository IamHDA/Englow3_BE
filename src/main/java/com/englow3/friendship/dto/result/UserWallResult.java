package com.englow3.friendship.dto.result;

import java.util.UUID;

/**
 * The top of an account's wall for the signed-in viewer. {@code friendCount} is null when the relationship is
 * {@code NOT_APPLICABLE}: staff and an account that cannot have friends show no count.
 */
public record UserWallResult(UUID userId, RelationshipResult relationship, Long friendCount,
        WallProfileResult profile) {
}
