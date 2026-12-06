package com.englow3.friendship.service.impl;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.friendship.api.FriendshipReader;
import com.englow3.friendship.entity.FriendshipStatus;
import com.englow3.friendship.repository.FriendshipRepository;

import lombok.RequiredArgsConstructor;

/** Reads only, and caches nothing: an unfriend must take effect on the very next request. */
@Service
@RequiredArgsConstructor
public class FriendshipReaderImpl implements FriendshipReader {

    private final FriendshipRepository friendshipRepo;

    @Override
    @Transactional(readOnly = true)
    public boolean areFriends(UUID a, UUID b) {
        return friendshipRepo.existsByStatusAndRequesterIdAndAddresseeId(FriendshipStatus.ACCEPTED, a, b)
                || friendshipRepo.existsByStatusAndRequesterIdAndAddresseeId(FriendshipStatus.ACCEPTED, b, a);
    }

    @Override
    @Transactional(readOnly = true)
    public Set<UUID> friendIdsOf(UUID userId) {
        return new HashSet<>(friendshipRepo.findFriendIdsOf(userId));
    }
}
