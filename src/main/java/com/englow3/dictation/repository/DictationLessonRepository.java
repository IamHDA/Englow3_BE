package com.englow3.dictation.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.dictation.entity.DictationLesson;
import com.englow3.dictation.entity.DictationLessonStatus;

import jakarta.persistence.LockModeType;

public interface DictationLessonRepository extends JpaRepository<DictationLesson, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from DictationLesson l where l.id = :id")
    Optional<DictationLesson> findByIdForUpdate(@Param("id") UUID id);

    // cast(:title as String) in the searches below: a null title otherwise reaches Postgres
    // untyped, is inferred as bytea, and lower() fails.
    @Query("select c from DictationLesson c where (:status is null or c.status = :status) and (:title is null or lower(c.title) like lower(concat('%', cast(:title as String), '%'))) and (c.createdByUserId = :author or c.status = com.englow3.dictation.entity.DictationLessonStatus.PUBLISHED)")
    Page<DictationLesson> searchVisibleForAuthoring(@Param("status") DictationLessonStatus status,
            @Param("title") String title, @Param("author") UUID author, Pageable pageable);

    boolean existsBySlugAndIdNot(String slug, UUID id);

    boolean existsBySlug(String slug);

    @Query("""
            select l from DictationLesson l
            where l.status = :status
              and (:topic is null or l.topic = :topic)
              and (:title is null or lower(l.title) like lower(concat('%', cast(:title as String), '%')))
            """)
    Page<DictationLesson> searchByStatus(@Param("status") DictationLessonStatus status, @Param("topic") String topic,
            @Param("title") String title, Pageable pageable);

    @Query("""
            select c from DictationLesson c
            where (:status is null or c.status = :status)
              and (:title is null or lower(c.title) like lower(concat('%', cast(:title as String), '%')))
            """)
    Page<DictationLesson> searchForAuthoring(@Param("status") DictationLessonStatus status,
            @Param("title") String title, Pageable pageable);
}
