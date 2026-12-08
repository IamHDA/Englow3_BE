package com.englow3.friendship.api;

import java.util.Set;
import java.util.UUID;

public interface FriendshipReader {

    boolean areFriends(UUID a, UUID b);

    Set<UUID> friendIdsOf(UUID userId);
}
