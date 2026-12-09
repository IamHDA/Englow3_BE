package com.englow3.authoringdraft.entity;

import java.time.Instant;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;

/**
 * What an author has typed into a content editor and not saved yet. It is private to its author, and no one checks it
 * is valid: that is what "save draft" of the content itself is for.
 */
@Entity
@Table(name = "authoring_drafts")
@Getter
public class AuthoringDraft extends BasePersistedEntity {

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 32)
    private DraftContentType contentType;

    /** Null while the content does not exist yet. */
    @Column(updatable = false)
    private UUID contentId;

    @Column(nullable = false, updatable = false)
    private UUID authorUserId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false)
    private String document;

    /** Counts writes of this draft, so a stale tab cannot overwrite a newer one. Not the content's own version. */
    @Version
    private long version;

    @Column(nullable = false)
    private Instant savedAt;

    protected AuthoringDraft() {
    }

    public static AuthoringDraft start(DraftContentType type, UUID contentId, UUID authorId, String document,
            Instant now) {
        AuthoringDraft draft = new AuthoringDraft();
        draft.id = UUID.randomUUID();
        draft.contentType = type;
        draft.contentId = contentId;
        draft.authorUserId = authorId;
        draft.document = document;
        draft.savedAt = now;
        return draft;
    }

    /** Overwrites the document, if the caller has seen the latest write. The version moves on when it is flushed. */
    public void replace(long expectedVersion, String document, Instant now) {
        if (expectedVersion != version) {
            throw new ConflictException("CONTENT_CHANGED", "Another tab changed this draft. Reload it");
        }
        this.document = document;
        this.savedAt = now;
    }

    public void requireOwnedBy(UUID userId) {
        if (!authorUserId.equals(userId)) {
            throw new ForbiddenException("This draft belongs to someone else");
        }
    }
}
