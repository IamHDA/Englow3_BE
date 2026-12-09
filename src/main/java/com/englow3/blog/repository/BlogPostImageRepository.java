package com.englow3.blog.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.englow3.blog.entity.BlogPostImage;

public interface BlogPostImageRepository extends JpaRepository<BlogPostImage, UUID> {

    List<BlogPostImage> findByIdIn(Collection<UUID> ids);

    List<BlogPostImage> findByPostId(UUID postId);

    @Query("select i.objectKey from BlogPostImage i where i.postId = :post")
    List<String> findKeysByPostId(@Param("post") UUID postId);

    @Modifying(flushAutomatically = true)
    @Query("""
            update BlogPostImage i set i.postId = :post
            where i.id in :ids and i.postId is null and i.uploaderId = :uploader
            """)
    int attach(@Param("post") UUID postId, @Param("ids") Collection<UUID> ids, @Param("uploader") UUID uploaderId);

    List<BlogPostImage> findTop100ByPostIdIsNullAndCreatedAtBeforeOrderByCreatedAtAsc(Instant before);

    @Modifying
    @Query("delete from BlogPostImage i where i.id = :id and i.postId is null")
    int deleteIfUnattached(@Param("id") UUID id);
}
