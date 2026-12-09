package com.englow3.user.api;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface PublicProfileReader {

    record PublicProfile(UUID id, String displayName, String avatarUrl) {
    }

    record WallProfile(UUID userId, String displayName, String avatarUrl, String bannerUrl, boolean staff,
            Instant joinedAt) {
    }

    Map<UUID, PublicProfile> profiles(Collection<UUID> ids);

    WallProfile requireWallProfile(UUID id);

    boolean isLearner(UUID id);

    Set<UUID> lockLearners(Collection<UUID> ids);

    Page<PublicProfile> searchLearners(String term, Collection<UUID> excludedIds, Pageable page);
}
