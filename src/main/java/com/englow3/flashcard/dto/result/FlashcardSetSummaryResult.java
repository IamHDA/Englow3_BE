package com.englow3.flashcard.dto.result;

import java.time.Instant;
import java.util.UUID;

import com.englow3.flashcard.entity.FlashcardSet;
import com.englow3.flashcard.entity.FlashcardSetKind;
import com.englow3.flashcard.entity.FlashcardSetVisibility;

public record FlashcardSetSummaryResult(UUID id, String slug, String name, String description, String topic,
        String targetLevel, long cardCount, long dueCount, long masteredCount, Instant lastStudiedAt,
        FlashcardSetKind kind, FlashcardSetVisibility visibility, UUID ownerId, Owner owner, boolean canEdit) {

    public record Owner(UUID id, String displayName, String avatarUrl) {
    }

    public static FlashcardSetSummaryResult of(FlashcardSet set, UUID viewerId, long cardCount, long dueCount,
            long masteredCount, Instant lastStudiedAt) {
        return new FlashcardSetSummaryResult(set.getId(), set.getSlug(), set.getName(), set.getDescription(),
                set.getTopic(), set.getTargetLevel(), cardCount, dueCount, masteredCount, lastStudiedAt, set.getKind(),
                set.getVisibility(), set.isPersonal() ? set.getCreatedByUserId() : null, null,
                viewerId != null && set.isOwnedBy(viewerId));
    }

    public FlashcardSetSummaryResult withOwner(Owner owner) {
        return new FlashcardSetSummaryResult(id, slug, name, description, topic, targetLevel, cardCount, dueCount,
                masteredCount, lastStudiedAt, kind, visibility, ownerId, owner, canEdit);
    }
}
