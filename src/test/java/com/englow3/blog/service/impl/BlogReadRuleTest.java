package com.englow3.blog.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.englow3.blog.entity.BlogPost;
import com.englow3.blog.entity.BlogPostStatus;

/**
 * The rule every blog use case reads a post by. The services that ask it are tested with it mocked, so what the answer
 * is - for each status and for an erased author - is settled here and nowhere else.
 */
class BlogReadRuleTest {

    private final BlogReadRule rule = new BlogReadRule();

    private final UUID viewer = UUID.randomUUID();
    private final UUID author = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-11-16T10:00:00Z");

    private BlogPost post(UUID authorId, BlogPostStatus status) {
        BlogPost post = BlogPost.publish(authorId, "Title", "body", Set.of(), now);
        ReflectionTestUtils.setField(post, "status", status);
        return post;
    }

    @Nested
    class ReadingAPost {

        @Test
        void aPublishedPostIsRead() {
            assertThat(rule.canRead(post(author, BlogPostStatus.PUBLISHED), viewer)).isTrue();
        }

        @Test
        void aHiddenOrRemovedPostIsNotReadBySomeoneWhoIsNotItsAuthor() {
            assertThat(rule.canRead(post(author, BlogPostStatus.HIDDEN), viewer)).isFalse();
            assertThat(rule.canRead(post(author, BlogPostStatus.REMOVED), viewer)).isFalse();
        }

        @Test
        void anAuthorReadsTheirOwnPostInEveryStatus() {
            for (BlogPostStatus status : BlogPostStatus.values()) {
                assertThat(rule.canRead(post(viewer, status), viewer)).as(status.name()).isTrue();
            }
        }

        @Test
        void aPostWhoseAuthorIsErasedIsReadWhilePublished() {
            assertThat(rule.canRead(post(null, BlogPostStatus.PUBLISHED), viewer)).isTrue();
        }

        @Test
        void aPostWhoseAuthorIsErasedIsNobodysOnceHidden() {
            assertThat(rule.canRead(post(null, BlogPostStatus.HIDDEN), viewer)).isFalse();
            assertThat(rule.canRead(post(null, BlogPostStatus.REMOVED), viewer)).isFalse();
        }
    }
}
