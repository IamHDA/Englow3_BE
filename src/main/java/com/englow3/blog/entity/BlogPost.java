package com.englow3.blog.entity;

import java.time.Instant;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import com.englow3.blog.helper.ModerationReason;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;

@Entity
@Table(name = "blog_posts")
@Getter
public class BlogPost extends BasePersistedEntity {

    static final int MAX_TITLE_LENGTH = 200;
    static final int MAX_BODY_LENGTH = 20_000;
    static final int MAX_TAGS = 8;

    @Column(name = "author_id", updatable = false)
    private UUID authorId;

    @Column(nullable = false, length = MAX_TITLE_LENGTH)
    private String title;

    @Column(nullable = false, columnDefinition = "text")
    private String body;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BlogPostStatus status;

    @Version
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "edited_at")
    private Instant editedAt;

    @Column(name = "moderation_note", length = ModerationReason.MAX_LENGTH)
    private String moderationNote;

    @ElementCollection
    @CollectionTable(name = "blog_post_tags", joinColumns = @JoinColumn(name = "post_id"))
    @Getter(AccessLevel.NONE)
    private Set<BlogTag> tags = new HashSet<>();

    protected BlogPost() {
    }

    public static BlogPost publish(UUID authorId, String title, String body, Set<BlogTag> tags, Instant now) {
        BlogPost post = new BlogPost();
        post.id = UUID.randomUUID();
        post.authorId = authorId;
        post.title = validTitle(title);
        post.body = validBody(body);
        post.tags = validTags(tags);
        post.status = BlogPostStatus.PUBLISHED;
        post.createdAt = now;
        post.updatedAt = now;
        return post;
    }

    public void edit(UUID actorId, String title, String body, Set<BlogTag> tags, Instant now) {
        // ------------- [1]. Only the author, and only while the post is published -------------
        if (!isAuthor(actorId)) {
            throw new ForbiddenException("BLOG_POST_NOT_AUTHOR", "Only the author can edit a post");
        }
        if (status != BlogPostStatus.PUBLISHED) {
            throw new ConflictException("BLOG_POST_NOT_EDITABLE", "A hidden or removed post cannot be edited");
        }
        // ------------- [2]. Validate everything before changing anything -------------
        String newTitle = validTitle(title);
        String newBody = validBody(body);
        Set<BlogTag> newTags = validTags(tags);

        // ------------- [3]. Apply the edit -------------
        this.title = newTitle;
        this.body = newBody;
        this.tags.clear();
        this.tags.addAll(newTags);
        this.editedAt = now;
        this.updatedAt = now;
    }

    public void hide(String reason, Instant now) {
        if (status != BlogPostStatus.PUBLISHED) {
            throw invalidTransition("Only a published post can be hidden");
        }
        moderate(BlogPostStatus.HIDDEN, ModerationReason.valid(reason), now);
    }

    public void restore(Instant now) {
        if (status != BlogPostStatus.HIDDEN) {
            throw invalidTransition("Only a hidden post can be restored");
        }
        moderate(BlogPostStatus.PUBLISHED, null, now);
    }

    public void remove(String reason, Instant now) {
        if (status == BlogPostStatus.REMOVED) {
            throw invalidTransition("The post is already removed");
        }
        moderate(BlogPostStatus.REMOVED, ModerationReason.valid(reason), now);
    }

    private void moderate(BlogPostStatus newStatus, String note, Instant now) {
        this.status = newStatus;
        this.moderationNote = note;
        this.updatedAt = now;
    }

    private static ConflictException invalidTransition(String message) {
        return new ConflictException("BLOG_MODERATION_INVALID_TRANSITION", message);
    }

    public void ensureDeletableBy(UUID actorId) {
        if (!isAuthor(actorId)) {
            throw new ForbiddenException("BLOG_POST_NOT_AUTHOR", "Only the author can delete a post");
        }
        if (status != BlogPostStatus.PUBLISHED) {
            throw new ConflictException("BLOG_POST_MODERATED", "A hidden or removed post cannot be deleted");
        }
    }

    public void ensureOpenForInteraction() {
        if (!isOpenForInteraction()) {
            throw new ConflictException("BLOG_POST_NOT_OPEN",
                    "A hidden or removed post cannot be commented on, liked or saved");
        }
    }

    public void ensureReportable() {
        if (status != BlogPostStatus.PUBLISHED) {
            throw new ConflictException("BLOG_POST_NOT_OPEN", "A hidden or removed post cannot be reported");
        }
    }

    public boolean isOpenForInteraction() {
        return status == BlogPostStatus.PUBLISHED;
    }

    public boolean isEditableBy(UUID userId) {
        return isAuthor(userId) && status == BlogPostStatus.PUBLISHED;
    }

    public boolean isAuthor(UUID userId) {
        return authorId != null && authorId.equals(userId);
    }

    public boolean isReadableBy(UUID viewerId) {
        return status == BlogPostStatus.PUBLISHED || isAuthor(viewerId);
    }

    public Set<BlogTag> getTags() {
        return Collections.unmodifiableSet(tags);
    }

    private static String validTitle(String title) {
        String stripped = title == null ? "" : title.strip();
        if (stripped.isEmpty() || stripped.length() > MAX_TITLE_LENGTH) {
            throw new BadRequestException("BLOG_TITLE_INVALID",
                    "A title needs 1 to %d characters".formatted(MAX_TITLE_LENGTH));
        }
        return stripped;
    }

    private static String validBody(String body) {
        if (body == null || body.isBlank() || body.length() > MAX_BODY_LENGTH) {
            throw new BadRequestException("BLOG_BODY_INVALID",
                    "A post needs 1 to %d characters of text".formatted(MAX_BODY_LENGTH));
        }
        return body;
    }

    private static Set<BlogTag> validTags(Set<BlogTag> tags) {
        if (tags.size() > MAX_TAGS) {
            throw new BadRequestException("BLOG_TOO_MANY_TAGS", "A post may have at most %d tags".formatted(MAX_TAGS));
        }
        return new HashSet<>(tags);
    }
}
