package com.englow3.user.service.impl;

import java.time.Clock;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.user.entity.User;
import com.englow3.user.repository.UserRepository;
import com.englow3.user.service.UserTourService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class UserTourServiceImpl implements UserTourService {

    private final UserRepository userRepo;
    private final CurrentUser currentUser;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public boolean completed() {
        return userRepo.findByAuthProviderId(currentUser.authProviderId()).orElseThrow(UserTourServiceImpl::notFound)
                .hasCompletedTour();
    }

    @Override
    @Transactional
    public void complete() {
        userRepo.lockByAuthProviderId(currentUser.authProviderId()).orElseThrow(UserTourServiceImpl::notFound)
                .completeTour(clock.instant());
    }

    private static NotFoundException notFound() {
        return new NotFoundException("USER_NOT_FOUND", "No user is linked to this account");
    }
}
