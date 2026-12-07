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

/**
 * Everything the signed-in learner does with friends and friend requests. Page order is fixed by the service; only the
 * page number and size of the {@link Pageable} are used.
 * <p>
 * Orchestrates requests, friendships and the friend search. Learner-only writes first lock the participants' roles,
 * then take the pair's advisory lock and read afterwards. A promotion cannot race the role check, and crossed requests
 * cannot both create a row. Single-row rules live in {@link Friendship}.
 */
@Service
@RequiredArgsConstructor
public class FriendshipService {

    /** Below this a search would list almost everyone, which is what the minimum is there to prevent. */
    private static final int MIN_SEARCH_TERM_LENGTH = 2;

    private final UserDirectory userDirectory;
    private final PublicProfileReader publicProfileReader;
    private final FriendshipRepository friendshipRepo;
    private final Clock clock;

    /**
     * Asks {@code addresseeId} to be a friend. Asking someone who has already asked the caller accepts that request
     * instead, and asking again while the caller's own request is waiting hands the same request back.
     */
    @Transactional
    public FriendRequestOutcome sendRequest(SendFriendRequestCommand command) {
        UUID me = userDirectory.requireCurrentUserId();
        UUID other = command.addresseeId();
        requireLearnerPair(me, other);

        friendshipRepo.lockPair(Friendship.pairKey(me, other));

        Instant now = Instant.now(clock);
        Optional<Friendship> existing = friendshipRepo.findPair(me, other);
        if (existing.isEmpty()) {
            Friendship created = friendshipRepo.save(Friendship.request(me, other, now));
            return new FriendRequestOutcome(requestResult(created, other), true);
        }
        Friendship friendship = existing.get();
        if (friendship.getStatus() == FriendshipStatus.ACCEPTED) {
            throw new ConflictException("ALREADY_FRIENDS", "You are already friends");
        }
        if (!friendship.isRequestedBy(me)) {
            // The other learner asked first: both want it, so this is the answer to their request.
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

    /** Declines the request when the caller is the one invited, cancels it when the caller sent it. */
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
        String trimmed = term == null ? "" : term.trim();
        if (trimmed.length() < MIN_SEARCH_TERM_LENGTH) {
            throw new BadRequestException("SEARCH_TERM_TOO_SHORT",
                    "Type at least %d characters to search".formatted(MIN_SEARCH_TERM_LENGTH));
        }
        UUID me = userDirectory.requireCurrentUserId();
        requireLearnerCaller(me);

        // The caller is left out of their own search, which also means the "not in" it builds is never empty.
        Page<PublicProfile> found = publicProfileReader.searchLearners(trimmed, Set.of(me),
                ordered(page, "displayName"));
        if (found.isEmpty()) {
            return new PageImpl<>(List.of(), found.getPageable(), found.getTotalElements());
        }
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

    /**
     * How the caller stands with {@code otherUserId}. Never fails for a relationship reason: the caller themselves is
     * {@code SELF}, and staff or an unknown id is {@code NOT_APPLICABLE}.
     */
    @Transactional(readOnly = true)
    public RelationshipResult relationshipWith(UUID otherUserId) {
        UUID me = userDirectory.requireCurrentUserId();
        if (otherUserId.equals(me)) {
            return new RelationshipResult(otherUserId, RelationshipStatus.SELF, null);
        }
        // A wall can be opened by anyone and for anyone, so this answers with a state rather than an error: staff, and
        // an id that names no account, simply have no friend actions.
        if (!publicProfileReader.isLearner(me) || !publicProfileReader.isLearner(otherUserId)) {
            return new RelationshipResult(otherUserId, RelationshipStatus.NOT_APPLICABLE, null);
        }
        Friendship friendship = friendshipRepo.findPair(me, otherUserId).orElse(null);
        RelationshipStatus relationship = relationshipOf(friendship, me);
        UUID requestId = relationship == RelationshipStatus.REQUEST_RECEIVED ? friendship.getId() : null;
        return new RelationshipResult(otherUserId, relationship, requestId);
    }

    /**
     * How many friends a learner has, for their wall. The number is public; the list is not. Staff and unknown ids
     * count zero.
     */
    @Transactional(readOnly = true)
    public long friendCountOf(UUID userId) {
        // Only the number is public, so anyone signed in may ask it.
        return friendshipRepo.countFriendsOf(userId);
    }

    /**
     * The top of an account's wall in one read: the profile, how the caller stands with it, and its friend count. An id
     * that names no account is a USER_NOT_FOUND, as for the profile alone. The relationship and the count are the
     * answers of {@link #relationshipWith} and {@link #friendCountOf}; the count is left out where the relationship is
     * {@code NOT_APPLICABLE}, since such an account has no friends to count.
     */
    @Transactional(readOnly = true)
    public UserWallResult wall(UUID userId) {
        WallProfile profile = publicProfileReader.requireWallProfile(userId);
        RelationshipResult relationship = relationshipWith(userId);
        Long friendCount = relationship.relationship() == RelationshipStatus.NOT_APPLICABLE ? null
                : friendCountOf(userId);
        return new UserWallResult(userId, relationship, friendCount, new WallProfileResult(profile.userId(),
                profile.displayName(), profile.avatarUrl(), profile.bannerUrl(), profile.staff(), profile.joinedAt()));
    }

    /**
     * The request behind {@code requestId}, read after the pair's lock is held. The pair is found first without loading
     * the entity, so the lock is taken before the first load and the load sees the latest committed state. Someone
     * else's request is reported as missing, so a request id says nothing about other people's.
     */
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

    /** Only the page number and size come from the caller; the order is the service's, so it is always stable. */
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

    /** One call for the whole page, never one per row. */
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
