package com.englow3.user.service;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.user.api.UserDirectory;
import com.englow3.user.repository.UserRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class UserDirectoryImpl implements UserDirectory {
    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public String currentRole() {
        return userRepo.roleByAuthProviderId(currentUser.authProviderId()).map(Enum::name).orElse(null);
    }

    @Override
    public UUID authoringScope() {
        return currentUser.hasRole("ADMIN") ? null : requireCurrentUserId();
    }

    private static final int MAX_CACHED_IDS = 10_000;

    private final UserRepository userRepo;
    private final CurrentUser currentUser;

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public boolean isBackOfficeUser(UUID id) {
        return userRepo.findById(id).map(user -> java.util.Set.of("ADMIN", "STAFF").contains(user.getRole().name()))
                .orElse(false);
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public java.util.List<StaffMember> backOfficeUsers() {
        return userRepo.backOfficeUsers().stream().map(user -> new StaffMember(user.getId(), user.getDisplayName()))
                .toList();
    }

    private final Map<UUID, UUID> userIds = new ConcurrentHashMap<>();

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public Map<UUID, String> displayNames(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return userRepo.findAllById(ids).stream()
                .collect(Collectors.toMap(user -> user.getId(), user -> user.getDisplayName()));
    }

    @Override
    public void forget(UUID authProviderId) {
        userIds.remove(authProviderId);
    }

    public UUID requireCurrentUserId() {
        UUID authProviderId = currentUser.authProviderId();
        UUID cached = userIds.get(authProviderId);
        if (cached != null) {
            return cached;
        }
        UUID userId = userRepo.findByAuthProviderId(authProviderId).map(user -> user.getId())
                .orElseThrow(() -> new NotFoundException("USER_NOT_FOUND",
                        "No user is linked to auth provider id %s".formatted(authProviderId)));
        if (userIds.size() >= MAX_CACHED_IDS) {
            userIds.clear();
        }
        userIds.put(authProviderId, userId);
        return userId;
    }
}
