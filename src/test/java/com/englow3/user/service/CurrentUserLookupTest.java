package com.englow3.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.user.entity.User;
import com.englow3.user.repository.UserRepository;

class CurrentUserLookupTest {

    private final UserRepository userRepo = mock(UserRepository.class);
    private final CurrentUser currentUser = mock(CurrentUser.class);
    private final UUID authProviderId = UUID.randomUUID();

    @Test
    void loadsTheRowOfTheSignedInUserWithoutLockingIt() {
        User user = mock(User.class);
        when(currentUser.authProviderId()).thenReturn(authProviderId);
        when(userRepo.findByAuthProviderId(authProviderId)).thenReturn(Optional.of(user));

        assertThat(CurrentUserLookup.require(userRepo, currentUser)).isSameAs(user);

        verify(userRepo).findByAuthProviderId(authProviderId);
        verifyNoMoreInteractions(userRepo);
    }

    @Test
    void failsWhenTheTokenIsLinkedToNoUserRow() {
        when(currentUser.authProviderId()).thenReturn(authProviderId);
        when(userRepo.findByAuthProviderId(authProviderId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> CurrentUserLookup.require(userRepo, currentUser))
                .isInstanceOfSatisfying(NotFoundException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("USER_NOT_FOUND");
                    assertThat(e.getMessage()).isEqualTo("No user is linked to auth provider id " + authProviderId);
                });
    }
}
