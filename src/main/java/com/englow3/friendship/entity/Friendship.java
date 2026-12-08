package com.englow3.friendship.entity;

import java.time.Instant;
import java.util.UUID;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "friendships")
@Getter
public class Friendship extends BasePersistedEntity {

    @Column(name = "requester_id", nullable = false, updatable = false)
    private UUID requesterId;

    @Column(name = "addressee_id", nullable = false, updatable = false)
    private UUID addresseeId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private FriendshipStatus status;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    protected Friendship() {
    }

    public static Friendship request(UUID requesterId, UUID addresseeId, Instant now) {
        if (requesterId.equals(addresseeId)) {
            throw new BadRequestException("FRIENDSHIP_SELF", "You cannot befriend yourself");
        }
        Friendship friendship = new Friendship();
        friendship.id = UUID.randomUUID();
        friendship.requesterId = requesterId;
        friendship.addresseeId = addresseeId;
        friendship.status = FriendshipStatus.PENDING;
        friendship.requestedAt = now;
        return friendship;
    }

    public void accept(UUID actorId, Instant now) {
        requirePending();
        if (!actorId.equals(addresseeId)) {
            throw new ForbiddenException("FRIEND_REQUEST_NOT_ADDRESSEE", "Only the person invited can accept");
        }
        status = FriendshipStatus.ACCEPTED;
        acceptedAt = now;
    }

    public void ensureWithdrawableBy(UUID actorId) {
        requirePending();
        requireInvolved(actorId);
    }

    public void ensureUnfriendableBy(UUID actorId) {
        if (status != FriendshipStatus.ACCEPTED) {
            throw new ConflictException("FRIENDSHIP_NOT_ACCEPTED", "You are not friends yet");
        }
        requireInvolved(actorId);
    }

    public boolean involves(UUID userId) {
        return requesterId.equals(userId) || addresseeId.equals(userId);
    }

    public UUID otherParty(UUID userId) {
        if (requesterId.equals(userId)) {
            return addresseeId;
        }
        if (addresseeId.equals(userId)) {
            return requesterId;
        }
        throw new IllegalArgumentException("User %s is not part of this friendship".formatted(userId));
    }

    public boolean isRequestedBy(UUID userId) {
        return requesterId.equals(userId);
    }

    public static String pairKey(UUID a, UUID b) {
        String first = a.toString();
        String second = b.toString();
        return first.compareTo(second) <= 0 ? "friendship:" + first + ":" + second
                : "friendship:" + second + ":" + first;
    }

    private void requirePending() {
        if (status != FriendshipStatus.PENDING) {
            throw new ConflictException("FRIEND_REQUEST_NOT_PENDING", "This request has already been answered");
        }
    }

    private void requireInvolved(UUID actorId) {
        if (!involves(actorId)) {
            throw new ForbiddenException("FRIENDSHIP_NOT_INVOLVED", "This is not your friendship");
        }
    }
}
