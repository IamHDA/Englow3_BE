package com.englow3.blog.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "blog_post_likes")
@Getter
public class BlogPostLike {

    @EmbeddedId
    private BlogPostLikeId id;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected BlogPostLike() {
    }
}
