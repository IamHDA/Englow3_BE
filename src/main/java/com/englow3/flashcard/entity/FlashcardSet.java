package com.englow3.flashcard.entity;

import java.time.Instant;
import java.util.UUID;

import com.englow3.flashcard.dto.command.CreateFlashcardSetCommand;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;

import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import jakarta.persistence.Version;

@Entity
@Table(name = "flashcard_sets")
@Getter
public class FlashcardSet {

    @Version
    private long version;

    @Column(name = "authoring_updated_at", nullable = false)
    private Instant authoringUpdatedAt;

    @Id
    private UUID id;

    @Column(nullable = false, unique = true)
    private String slug;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String description;

    @Column(nullable = false)
    private String topic;

    @Column(name = "target_level")
    private String targetLevel;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private FlashcardSetStatus status;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private UUID createdByUserId;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private FlashcardSetKind kind = FlashcardSetKind.CATALOGUE;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private FlashcardSetVisibility visibility = FlashcardSetVisibility.PUBLIC;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    @Embedded
    private ReviewTrail review = new ReviewTrail();

    public ReviewTrail getReview() {
        if (review == null) {
            review = new ReviewTrail();
        }
        return review;
    }

    protected FlashcardSet() {
    }

    public static FlashcardSet draft(String slug, String name, String description, String topic, String targetLevel,
            UUID createdByUserId, Instant now) {
        FlashcardSet set = new FlashcardSet();
        set.id = UUID.randomUUID();
        set.slug = slug;
        set.name = name;
        set.description = description == null ? "" : description;
        set.topic = topic;
        set.targetLevel = targetLevel;
        set.status = FlashcardSetStatus.DRAFT;
        set.createdByUserId = createdByUserId;
        set.authoringUpdatedAt = now;
        return set;
    }

    public static FlashcardSet personal(String name, String description, String topic, String targetLevel,
            FlashcardSetVisibility visibility, int selectedFriendCount, UUID ownerId, Instant now) {
        // ------------- [1]. Visibility must match the friends chosen -------------
        requireAudienceMatches(visibility, selectedFriendCount);
        // ------------- [2]. A personal set is published the moment it is made -------------
        FlashcardSet set = new FlashcardSet();
        set.id = UUID.randomUUID();
        set.slug = "personal-" + set.id;
        set.name = name;
        set.description = description == null ? "" : description;
        set.topic = topic;
        set.targetLevel = targetLevel;
        set.kind = FlashcardSetKind.PERSONAL;
        set.visibility = visibility;
        set.status = FlashcardSetStatus.PUBLISHED;
        set.publishedAt = now;
        set.createdByUserId = ownerId;
        set.authoringUpdatedAt = now;
        return set;
    }

    public void revisePersonal(String name, String description, String topic, String targetLevel,
            FlashcardSetVisibility visibility, int selectedFriendCount, long expectedVersion, Instant now) {
        requirePersonal();
        if (version != expectedVersion) {
            throw new ConflictException("CONTENT_CHANGED", "This item changed. Reload before saving again");
        }
        requireAudienceMatches(visibility, selectedFriendCount);
        this.name = name;
        this.description = description == null ? "" : description;
        this.topic = topic;
        this.targetLevel = targetLevel;
        this.visibility = visibility;
        this.authoringUpdatedAt = now;
    }

    private static void requireAudienceMatches(FlashcardSetVisibility visibility, int selectedFriendCount) {
        if (visibility == null) {
            throw new BadRequestException("FLASHCARD_SET_VISIBILITY_REQUIRED", "Choose who can see this set");
        }
        if (visibility == FlashcardSetVisibility.SELECTED_FRIENDS && selectedFriendCount == 0) {
            throw new BadRequestException("FLASHCARD_SET_NO_FRIENDS_SELECTED",
                    "Choose at least one friend who can see this set");
        }
        if (visibility != FlashcardSetVisibility.SELECTED_FRIENDS && selectedFriendCount > 0) {
            throw new BadRequestException("FLASHCARD_SET_FRIENDS_NOT_ALLOWED",
                    "Friends can only be chosen for a set shared with selected friends");
        }
    }

    public boolean isPersonal() {
        return kind == FlashcardSetKind.PERSONAL;
    }

    public boolean isOwnedBy(UUID userId) {
        return isPersonal() && createdByUserId.equals(userId);
    }

    public boolean isVisibleTo(UUID viewerId, boolean selectedFriend) {
        if (!isPersonal()) {
            return status == FlashcardSetStatus.PUBLISHED;
        }
        if (createdByUserId.equals(viewerId)) {
            return true;
        }
        return switch (visibility) {
            case PUBLIC -> true;
            case SELECTED_FRIENDS -> selectedFriend;
            case PRIVATE -> false;
        };
    }

    private void requirePersonal() {
        if (!isPersonal()) {
            throw new ConflictException("FLASHCARD_SET_NOT_PERSONAL", "Only a learner's own set can be edited here");
        }
    }

    private void requireCatalogue() {
        if (isPersonal()) {
            throw new ConflictException("FLASHCARD_SET_PERSONAL", "A learner's own set has no review lifecycle");
        }
    }

    public void publish(long cardCount, Instant now) {
        requireCatalogue();
        if (status != FlashcardSetStatus.DRAFT) {
            throw new ConflictException("FLASHCARD_SET_NOT_DRAFT",
                    "Only a draft set can be published; this one is %s".formatted(status));
        }
        requireCards(cardCount);
        this.status = FlashcardSetStatus.PUBLISHED;
        this.publishedAt = now;
    }

    public void submitForReview(long cardCount, Instant now) {
        requireCatalogue();
        if (status != FlashcardSetStatus.DRAFT && status != FlashcardSetStatus.REJECTED) {
            throw new ConflictException("FLASHCARD_SET_NOT_SUBMITTABLE",
                    "Only a draft or rejected set can be submitted; this one is %s".formatted(status));
        }
        requireCards(cardCount);
        this.status = FlashcardSetStatus.PENDING_REVIEW;
        getReview().markSubmitted(now);
    }

    public void approve(UUID reviewerId, long cardCount, Instant now) {
        requireCatalogue();
        requirePendingReview("approved");
        requireCards(cardCount);
        this.status = FlashcardSetStatus.PUBLISHED;
        this.publishedAt = now;
        getReview().markApproved(reviewerId, now);
    }

    public void reject(UUID reviewerId, String note, Instant now) {
        requireCatalogue();
        requirePendingReview("rejected");
        getReview().markRejected(reviewerId, note, now);
        this.status = FlashcardSetStatus.REJECTED;
    }

    private void requirePendingReview(String verb) {
        if (status != FlashcardSetStatus.PENDING_REVIEW) {
            throw new ConflictException("FLASHCARD_SET_NOT_PENDING_REVIEW",
                    "Only a set waiting on review can be %s; this one is %s".formatted(verb, status));
        }
    }

    private static void requireCards(long cardCount) {
        if (cardCount == 0) {
            throw new ConflictException("FLASHCARD_SET_EMPTY", "A set with no cards cannot be published");
        }
    }

    /** Cards are imported in bulk only into a catalogue set that has not left its draft yet. */
    public void requireImportable() {
        requireCatalogue();
        if (status != FlashcardSetStatus.DRAFT) {
            throw new ConflictException("FLASHCARD_SET_NOT_DRAFT",
                    "Cards can only be imported into a draft set; this one is %s".formatted(status));
        }
    }

    public void requireAppendable(boolean callerIsAdministrator) {
        requireCatalogue();
        switch (status) {
            case DRAFT, REJECTED -> {
            }
            case PUBLISHED -> {
                if (!callerIsAdministrator) {
                    throw new ForbiddenException("Only an administrator can add to a published set");
                }
            }
            case PENDING_REVIEW, ARCHIVED -> throw new ConflictException("FLASHCARD_SET_NOT_EDITABLE",
                    "Nothing can be added to a set that is %s".formatted(status));
        }
    }

    public void updateDraft(CreateFlashcardSetCommand source, long expectedVersion, Instant now) {
        // ------------- [1]. Only a catalogue draft or rejected set, at the editor's version -------------
        requireCatalogue();
        if ((status != FlashcardSetStatus.DRAFT && status != FlashcardSetStatus.REJECTED) || publishedAt != null) {
            throw new ConflictException("CONTENT_NOT_EDITABLE",
                    "Only an unpublished draft or rejected item can be edited");
        }
        if (version != expectedVersion) {
            throw new ConflictException("CONTENT_CHANGED", "This item changed. Reload before saving again");
        }
        // ------------- [2]. Overwrite its fields -------------
        this.slug = source.slug();
        this.name = source.name();
        this.description = source.description();
        this.topic = source.topic();
        this.targetLevel = source.targetLevel();
        authoringUpdatedAt = now;
    }

    public void touchContent(Instant now) {
        authoringUpdatedAt = now;
    }

    public void restore() {
        requireCatalogue();
        if (status != FlashcardSetStatus.ARCHIVED) {
            throw new ConflictException("FLASHCARD_SET_NOT_ARCHIVED", "Only an archived set can be restored");
        }
        this.status = publishedAt != null ? FlashcardSetStatus.PUBLISHED : FlashcardSetStatus.DRAFT;
    }

    public void archive() {
        requireCatalogue();
        if (status == FlashcardSetStatus.ARCHIVED) {
            throw new ConflictException("ALREADY_ARCHIVED", "This set is already archived");
        }
        this.status = FlashcardSetStatus.ARCHIVED;
    }
}
