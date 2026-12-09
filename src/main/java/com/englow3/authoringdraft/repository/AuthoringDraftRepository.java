package com.englow3.authoringdraft.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.authoringdraft.dto.projection.AuthoringDraftSummaryRow;
import com.englow3.authoringdraft.entity.AuthoringDraft;

/** A null {@code contentId} below is the author's not-yet-created content, which no other row can match. */
public interface AuthoringDraftRepository extends JpaRepository<AuthoringDraft, UUID> {

    /** A derived query turns a null argument into {@code is null}. */
    Optional<AuthoringDraft> findByAuthorUserIdAndContentTypeAndContentId(UUID authorUserId, DraftContentType type,
            UUID contentId);

    long countByAuthorUserId(UUID authorUserId);

    /** Without the documents, which can be 2 MB each. */
    List<AuthoringDraftSummaryRow> findByAuthorUserIdOrderBySavedAtDesc(UUID authorUserId);

    // Bulk deletes, not entity deletes: a draft written by another tab meanwhile must not fail the caller's save.
    @Modifying
    @Query("""
            delete from AuthoringDraft d
             where d.authorUserId = :author and d.contentType = :type and d.contentId is not distinct from :contentId
            """)
    int deleteOwn(@Param("author") UUID authorUserId, @Param("type") DraftContentType type,
            @Param("contentId") UUID contentId);

    @Modifying
    @Query("delete from AuthoringDraft d where d.contentType = :type and d.contentId = :contentId")
    int deleteAllOf(@Param("type") DraftContentType type, @Param("contentId") UUID contentId);

    @Modifying
    @Query("delete from AuthoringDraft d where d.savedAt < :cutoff")
    int deleteSavedBefore(@Param("cutoff") Instant cutoff);
}
