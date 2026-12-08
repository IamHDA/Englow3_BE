package com.englow3.blog.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.blog.entity.BlogComment;
import com.englow3.blog.entity.BlogCommentStatus;

import jakarta.persistence.LockModeType;

public interface BlogCommentRepository extends JpaRepository<BlogComment, UUID> {

    @Query("""
            select c from BlogComment c
            where c.postId = :post
              and (c.status = com.englow3.blog.entity.BlogCommentStatus.VISIBLE or c.authorId = :me)
            """)
    Page<BlogComment> findVisible(@Param("post") UUID postId, @Param("me") UUID me, Pageable page);

    long countByPostIdAndStatus(UUID postId, BlogCommentStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from BlogComment c where c.id = :id")
    Optional<BlogComment> findByIdForUpdate(@Param("id") UUID id);

    boolean existsByIdAndAuthorId(UUID id, UUID authorId);
}
