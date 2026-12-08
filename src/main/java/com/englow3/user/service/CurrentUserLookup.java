package com.englow3.user.service;

import java.util.UUID;

import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.user.entity.User;
import com.englow3.user.repository.UserRepository;

final class CurrentUserLookup {

    private CurrentUserLookup() {
    }

    static User require(UserRepository userRepo, CurrentUser currentUser) {
        UUID authProviderId = currentUser.authProviderId();
        return userRepo.findByAuthProviderId(authProviderId).orElseThrow(() -> new NotFoundException("USER_NOT_FOUND",
                "No user is linked to auth provider id %s".formatted(authProviderId)));
    }
}
