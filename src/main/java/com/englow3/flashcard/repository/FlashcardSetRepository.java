package com.englow3.flashcard.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.flashcard.entity.FlashcardSet;
import com.englow3.flashcard.entity.FlashcardSetStatus;

import jakarta.persistence.LockModeType;

public interface FlashcardSetRepository extends JpaRepository<FlashcardSet, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from FlashcardSet s where s.id = :setId and s.createdByUserId = :ownerId and s.kind = "
            + "com.englow3.flashcard.entity.FlashcardSetKind.PERSONAL")
    Optional<FlashcardSet> findOwnedPersonalByIdForUpdate(@Param("setId") UUID setId, @Param("ownerId") UUID ownerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from FlashcardSet s where s.id = :id")
    Optional<FlashcardSet> findByIdForUpdate(@Param("id") UUID id);

    // cast(:title as String) in the searches below: a null title otherwise reaches Postgres
    // untyped, is inferred as bytea, and lower() fails.
    @Query("select c from FlashcardSet c where c.kind = com.englow3.flashcard.entity.FlashcardSetKind.CATALOGUE and (:status is null or c.status = :status) and (:title is null or lower(c.name) like lower(concat('%', cast(:title as String), '%'))) and (c.createdByUserId = :author or c.status = com.englow3.flashcard.entity.FlashcardSetStatus.PUBLISHED)")
    Page<FlashcardSet> searchVisibleForAuthoring(@Param("status") FlashcardSetStatus status,
            @Param("title") String title, @Param("author") UUID author, Pageable pageable);

    boolean existsBySlugAndIdNot(String slug, UUID id);

    boolean existsBySlug(String slug);

    Optional<FlashcardSet> findBySlugAndStatus(String slug, FlashcardSetStatus status);

    @Query("""
            select s from FlashcardSet s
            where s.kind = com.englow3.flashcard.entity.FlashcardSetKind.CATALOGUE and s.status = :status
              and (:topic is null or s.topic = :topic)
              and (:title is null or lower(s.name) like lower(concat('%', cast(:title as String), '%')))
            """)
    Page<FlashcardSet> searchByStatus(@Param("status") FlashcardSetStatus status, @Param("topic") String topic,
            @Param("title") String title, Pageable pageable);

    @Query("""
            select c from FlashcardSet c
            where c.kind = com.englow3.flashcard.entity.FlashcardSetKind.CATALOGUE
              and (:status is null or c.status = :status)
              and (:title is null or lower(c.name) like lower(concat('%', cast(:title as String), '%')))
            """)
    Page<FlashcardSet> searchForAuthoring(@Param("status") FlashcardSetStatus status, @Param("title") String title,
            Pageable pageable);
}
