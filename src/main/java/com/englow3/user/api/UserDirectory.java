package com.englow3.user.api;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import com.englow3.shared.error.ForbiddenException;
import java.util.List;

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
            throw new ForbiddenException("CONTENT_NOT_OWNED", "You can only edit your own content");
        }
    }

    default boolean isBackOfficeUser(UUID id) {
        return false;
    }

    default List<StaffMember> backOfficeUsers() {
        return List.of();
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
