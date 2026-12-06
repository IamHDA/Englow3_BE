package com.englow3.friendship.api;

import java.util.Set;
import java.util.UUID;

/**
 * What the modules that show people (flashcard) may ask about learners' relationships. It exposes answers, never rows.
 */
public interface FriendshipReader {

    /** An accepted friendship between current learners. Role changes suspend it. */
    boolean areFriends(UUID a, UUID b);

    /**
     * Everyone {@code userId} is currently friends with, under the same rule as {@link #areFriends}. For checking a
     * whole list of people in one call, and for filtering what friends have shared.
     */
    Set<UUID> friendIdsOf(UUID userId);
}
