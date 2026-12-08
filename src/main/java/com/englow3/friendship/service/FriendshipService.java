package com.englow3.friendship.service;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.friendship.dto.command.SendFriendRequestCommand;
import com.englow3.friendship.dto.result.FriendRequestOutcome;
import com.englow3.friendship.dto.result.FriendRequestResult;
import com.englow3.friendship.dto.result.FriendResult;
import com.englow3.friendship.dto.result.LearnerSearchResult;
import com.englow3.friendship.dto.result.RelationshipResult;
import com.englow3.friendship.dto.result.UserWallResult;
import com.englow3.friendship.dto.result.WallProfileResult;
import com.englow3.friendship.entity.Friendship;
import com.englow3.friendship.entity.FriendshipStatus;
import com.englow3.friendship.entity.RelationshipStatus;
import com.englow3.friendship.repository.FriendshipRepository;
import com.englow3.friendship.repository.FriendshipRepository.PairIds;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.page.StablePage;
import com.englow3.user.api.PublicProfileReader;
import com.englow3.user.api.PublicProfileReader.PublicProfile;
import com.englow3.user.api.PublicProfileReader.WallProfile;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class FriendshipService {

    private static final int MIN_SEARCH_TERM_LENGTH = 2;

    private final UserDirectory userDirectory;
    private final PublicProfileReader publicProfileReader;
    private final FriendshipRepository friendshipRepo;
    private final Clock clock;

    @Transactional
    public FriendRequestOutcome sendRequest(SendFriendRequestCommand command) {
        // ------------- [1]. Both sides must be learners -------------
        UUID me = userDirectory.requireCurrentUserId();
        UUID other = command.addresseeId();
        requireLearnerPair(me, other);

        // ------------- [2]. Lock the pair so two requests cannot cross -------------
        friendshipRepo.lockPair(Friendship.pairKey(me, other));

        Instant now = Instant.now(clock);
        // ------------- [3]. No relationship yet: create the request -------------
        Optional<Friendship> existing = friendshipRepo.findPair(me, other);
        if (existing.isEmpty()) {
            Friendship created = friendshipRepo.save(Friendship.request(me, other, now));
            return new FriendRequestOutcome(requestResult(created, other), true);
        }
        // ------------- [4]. A request the other side sent is accepted instead -------------
        Friendship friendship = existing.get();
        if (friendship.getStatus() == FriendshipStatus.ACCEPTED) {
            throw new ConflictException("ALREADY_FRIENDS", "You are already friends");
        }
        if (!friendship.isRequestedBy(me)) {
            friendship.accept(me, now);
        }
        return new FriendRequestOutcome(requestResult(friendship, other), false);
    }

    @Transactional
    public FriendRequestOutcome accept(UUID requestId) {
        UUID me = userDirectory.requireCurrentUserId();
        requireLearnerCaller(me);

        Friendship friendship = lockAndLoad(requestId, me, true);
        friendship.accept(me, Instant.now(clock));
        return new FriendRequestOutcome(requestResult(friendship, friendship.otherParty(me)), false);
    }

    @Transactional
    public void withdraw(UUID requestId) {
        UUID me = userDirectory.requireCurrentUserId();

        Friendship friendship = lockAndLoad(requestId, me, false);
        friendship.ensureWithdrawableBy(me);
        friendshipRepo.delete(friendship);
    }

    @Transactional
    public void unfriend(UUID otherUserId) {
        UUID me = userDirectory.requireCurrentUserId();

        friendshipRepo.lockPair(Friendship.pairKey(me, otherUserId));
        Friendship friendship = friendshipRepo.findPair(me, otherUserId).orElseThrow(
                () -> new NotFoundException("FRIENDSHIP_NOT_FOUND", "You are not friends with this learner"));
        friendship.ensureUnfriendableBy(me);
        friendshipRepo.delete(friendship);
    }

    @Transactional(readOnly = true)
    public Page<FriendResult> friends(Pageable page) {
        UUID me = userDirectory.requireCurrentUserId();
        Page<Friendship> rows = friendshipRepo.findFriendships(me, ordered(page, "acceptedAt"));
        Map<UUID, PublicProfile> profiles = profilesOfOthers(rows.getContent(), me);
        return rows.map(friendship -> {
            UUID other = friendship.otherParty(me);
            PublicProfile profile = profiles.get(other);
            return new FriendResult(other, displayName(profile), avatarUrl(profile), friendship.getAcceptedAt());
        });
    }

    @Transactional(readOnly = true)
    public Page<FriendRequestResult> incomingRequests(Pageable page) {
        UUID me = userDirectory.requireCurrentUserId();
        Page<Friendship> rows = friendshipRepo.findByAddresseeIdAndStatus(me, FriendshipStatus.PENDING,
                ordered(page, "requestedAt"));
        return requestPage(rows, me);
    }

    @Transactional(readOnly = true)
    public Page<FriendRequestResult> outgoingRequests(Pageable page) {
        UUID me = userDirectory.requireCurrentUserId();
        Page<Friendship> rows = friendshipRepo.findByRequesterIdAndStatus(me, FriendshipStatus.PENDING,
                ordered(page, "requestedAt"));
        return requestPage(rows, me);
    }

    @Transactional(readOnly = true)
    public long incomingRequestCount() {
        return friendshipRepo.countByAddresseeIdAndStatus(userDirectory.requireCurrentUserId(),
                FriendshipStatus.PENDING);
    }

    @Transactional(readOnly = true)
    public Page<LearnerSearchResult> searchLearners(String term, Pageable page) {
        // ------------- [1]. Check the term and the caller -------------
        String trimmed = term == null ? "" : term.trim();
        if (trimmed.length() < MIN_SEARCH_TERM_LENGTH) {
            throw new BadRequestException("SEARCH_TERM_TOO_SHORT",
                    "Type at least %d characters to search".formatted(MIN_SEARCH_TERM_LENGTH));
        }
        UUID me = userDirectory.requireCurrentUserId();
        requireLearnerCaller(me);

        // ------------- [2]. Find matching learners -------------
        Page<PublicProfile> found = publicProfileReader.searchLearners(trimmed, Set.of(me),
                ordered(page, "displayName"));
        if (found.isEmpty()) {
            return new PageImpl<>(List.of(), found.getPageable(), found.getTotalElements());
        }
        // ------------- [3]. Add the caller's relationship with each of them -------------
        List<UUID> ids = found.getContent().stream().map(PublicProfile::id).toList();
        Map<UUID, Friendship> withMe = friendshipRepo.findPairsWith(me, ids).stream()
                .collect(Collectors.toMap(friendship -> friendship.otherParty(me), Function.identity()));
        return found.map(profile -> {
            Friendship friendship = withMe.get(profile.id());
            RelationshipStatus relationship = relationshipOf(friendship, me);
            UUID requestId = relationship == RelationshipStatus.REQUEST_RECEIVED ? friendship.getId() : null;
            return new LearnerSearchResult(profile.id(), profile.displayName(), profile.avatarUrl(), relationship,
                    requestId);
        });
    }

    @Transactional(readOnly = true)
    public RelationshipResult relationshipWith(UUID otherUserId) {
        UUID me = userDirectory.requireCurrentUserId();
        if (otherUserId.equals(me)) {
            return new RelationshipResult(otherUserId, RelationshipStatus.SELF, null);
        }
        if (!publicProfileReader.isLearner(me) || !publicProfileReader.isLearner(otherUserId)) {
            return new RelationshipResult(otherUserId, RelationshipStatus.NOT_APPLICABLE, null);
        }
        Friendship friendship = friendshipRepo.findPair(me, otherUserId).orElse(null);
        RelationshipStatus relationship = relationshipOf(friendship, me);
        UUID requestId = relationship == RelationshipStatus.REQUEST_RECEIVED ? friendship.getId() : null;
        return new RelationshipResult(otherUserId, relationship, requestId);
    }

    @Transactional(readOnly = true)
    public long friendCountOf(UUID userId) {
        return friendshipRepo.countFriendsOf(userId);
    }

    @Transactional(readOnly = true)
    public UserWallResult wall(UUID userId) {
        WallProfile profile = publicProfileReader.requireWallProfile(userId);
        RelationshipResult relationship = relationshipWith(userId);
        Long friendCount = relationship.relationship() == RelationshipStatus.NOT_APPLICABLE ? null
                : friendCountOf(userId);
        return new UserWallResult(userId, relationship, friendCount, new WallProfileResult(profile.userId(),
                profile.displayName(), profile.avatarUrl(), profile.bannerUrl(), profile.staff(), profile.joinedAt()));
    }

    private Friendship lockAndLoad(UUID requestId, UUID me, boolean accepting) {
        PairIds pair = friendshipRepo.findPairIds(requestId).orElseThrow(FriendshipService::requestNotFound);
        if (!me.equals(pair.getRequesterId()) && !me.equals(pair.getAddresseeId())) {
            throw requestNotFound();
        }
        if (accepting) {
            requireLearnerPair(me, me.equals(pair.getRequesterId()) ? pair.getAddresseeId() : pair.getRequesterId());
        }
        friendshipRepo.lockPair(Friendship.pairKey(pair.getRequesterId(), pair.getAddresseeId()));
        return friendshipRepo.findById(requestId).orElseThrow(FriendshipService::requestNotFound);
    }

    private static NotFoundException requestNotFound() {
        return new NotFoundException("FRIEND_REQUEST_NOT_FOUND", "No such friend request");
    }

    private void requireLearnerCaller(UUID me) {
        if (!publicProfileReader.isLearner(me)) {
            throw new ForbiddenException("FRIENDSHIP_LEARNERS_ONLY", "Only learners can use friends");
        }
    }

    private void requireLearnerPair(UUID me, UUID other) {
        Set<UUID> learners = publicProfileReader.lockLearners(new HashSet<>(List.of(me, other)));
        if (!learners.contains(me)) {
            throw new ForbiddenException("FRIENDSHIP_LEARNERS_ONLY", "Only learners can use friends");
        }
        if (!learners.contains(other)) {
            throw new NotFoundException("LEARNER_NOT_FOUND", "No such learner");
        }
    }

    private static Pageable ordered(Pageable page, String sortProperty) {
        return StablePage.of(
                PageRequest.of(page.getPageNumber(), page.getPageSize(), Sort.by(Sort.Direction.DESC, sortProperty)));
    }

    private Page<FriendRequestResult> requestPage(Page<Friendship> rows, UUID me) {
        Map<UUID, PublicProfile> profiles = profilesOfOthers(rows.getContent(), me);
        return rows.map(friendship -> {
            UUID other = friendship.otherParty(me);
            PublicProfile profile = profiles.get(other);
            return toRequestResult(friendship, other, profile);
        });
    }

    private Map<UUID, PublicProfile> profilesOfOthers(List<Friendship> rows, UUID me) {
        Set<UUID> others = rows.stream().map(friendship -> friendship.otherParty(me)).collect(Collectors.toSet());
        return publicProfileReader.profiles(others);
    }

    private FriendRequestResult requestResult(Friendship friendship, UUID other) {
        return toRequestResult(friendship, other, publicProfileReader.profiles(Set.of(other)).get(other));
    }

    private static FriendRequestResult toRequestResult(Friendship friendship, UUID other, PublicProfile profile) {
        return new FriendRequestResult(friendship.getId(), other, displayName(profile), avatarUrl(profile),
                friendship.getStatus(), friendship.getRequestedAt(), friendship.getAcceptedAt());
    }

    private static RelationshipStatus relationshipOf(Friendship friendship, UUID me) {
        if (friendship == null) {
            return RelationshipStatus.NONE;
        }
        if (friendship.getStatus() == FriendshipStatus.ACCEPTED) {
            return RelationshipStatus.FRIENDS;
        }
        return friendship.isRequestedBy(me) ? RelationshipStatus.REQUEST_SENT : RelationshipStatus.REQUEST_RECEIVED;
    }

    private static String displayName(PublicProfile profile) {
        return profile == null ? null : profile.displayName();
    }

    private static String avatarUrl(PublicProfile profile) {
        return profile == null ? null : profile.avatarUrl();
    }
}
