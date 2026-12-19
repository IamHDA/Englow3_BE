package com.englow3.blog.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.blog.entity.BlogPost;

import jakarta.persistence.LockModeType;

public interface BlogPostRepository extends JpaRepository<BlogPost, UUID> {

    @EntityGraph(attributePaths = "tags")
    Optional<BlogPost> findWithTagsById(UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from BlogPost p where p.id = :id")
    Optional<BlogPost> findByIdForUpdate(@Param("id") UUID id);

    boolean existsByIdAndAuthorId(UUID id, UUID authorId);
}
