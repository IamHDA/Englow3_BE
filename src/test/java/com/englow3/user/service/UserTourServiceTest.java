package com.englow3.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.user.entity.User;
import com.englow3.user.repository.UserRepository;
import com.englow3.user.service.impl.UserTourServiceImpl;

class UserTourServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-06T08:00:00Z");

    private final UserRepository userRepo = mock(UserRepository.class);
    private final CurrentUser currentUser = mock(CurrentUser.class);
    private final UserTourService service = new UserTourServiceImpl(userRepo, currentUser,
            Clock.fixed(NOW, ZoneOffset.UTC));
    private final UUID authId = UUID.randomUUID();
    private final User user = mock(User.class);

    @BeforeEach
    void authenticate() {
        when(currentUser.authProviderId()).thenReturn(authId);
        when(userRepo.findByAuthProviderId(authId)).thenReturn(Optional.of(user));
        when(userRepo.lockByAuthProviderId(authId)).thenReturn(Optional.of(user));
    }

    @Test
    void readsWhetherTheSignedInUserHasSeenTheirTour() {
        when(user.hasCompletedTour()).thenReturn(true);

        assertThat(service.completed()).isTrue();
    }

    @Test
    void recordsCompletionOnTheLockedUserRow() {
        service.complete();

        verify(user).completeTour(NOW);
    }

    @Test
    void refusesAnAccountWithoutALinkedUser() {
        when(userRepo.lockByAuthProviderId(authId)).thenReturn(Optional.empty());

        assertThatThrownBy(service::complete).isInstanceOf(NotFoundException.class);
    }
}
