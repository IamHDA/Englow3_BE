package com.englow3.user.api;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

public interface UserDirectory {
    default String currentRole() {
        return null;
    }

    default UUID authoringScope() {
        return requireCurrentUserId();
    }

    default void requireAuthorAccess(UUID authorId) {
        UUID scope = authoringScope();
        if (scope != null && !scope.equals(authorId)) {
            throw new com.englow3.shared.error.ForbiddenException("CONTENT_NOT_OWNED",
                    "You can only edit your own content");
        }
    }

    default boolean isBackOfficeUser(UUID id) {
        return false;
    }

    default java.util.List<StaffMember> backOfficeUsers() {
        return java.util.List.of();
    }

    record StaffMember(UUID id, String displayName) {
    }

    UUID requireCurrentUserId();

    default void forget(UUID authProviderId) {
    }

    default Map<UUID, String> displayNames(Collection<UUID> ids) {
        return Map.of();
    }
}
