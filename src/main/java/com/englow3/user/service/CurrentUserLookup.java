package com.englow3.user.service;

import java.util.UUID;

import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.user.entity.User;
import com.englow3.user.repository.UserRepository;

/** Loading the signed-in user's row for the services of this module that need the entity itself. */
final class CurrentUserLookup {

    private CurrentUserLookup() {
    }

    /**
     * The signed-in user, read without a lock - for a read, or a write that takes its lock some other way.
     *
     * @throws NotFoundException
     *             USER_NOT_FOUND when the token's subject is linked to no user row
     */
    static User require(UserRepository userRepo, CurrentUser currentUser) {
        UUID authProviderId = currentUser.authProviderId();
        return userRepo.findByAuthProviderId(authProviderId).orElseThrow(() -> new NotFoundException("USER_NOT_FOUND",
                "No user is linked to auth provider id %s".formatted(authProviderId)));
    }
}
