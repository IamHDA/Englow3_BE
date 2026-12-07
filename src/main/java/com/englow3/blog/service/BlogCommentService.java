package com.englow3.blog.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.blog.dto.command.SaveCommentCommand;
import com.englow3.blog.dto.result.BlogAuthorResult;
import com.englow3.blog.dto.result.BlogCommentResult;
import com.englow3.blog.entity.BlogComment;
import com.englow3.blog.entity.BlogPost;
import com.englow3.blog.repository.BlogCommentRepository;
import com.englow3.blog.repository.BlogPostRepository;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.ratelimit.UserRateLimiter;
import com.englow3.user.api.PublicProfileReader;
import com.englow3.user.api.PublicProfileReader.PublicProfile;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

/**
 * Flat comments on a post, under the same read rule as the post itself.
 * <p>
 * Comments under the post's own read rule: if the caller cannot read the post, they cannot list, write or edit comments
 * on it. The rules about a comment itself live in {@link BlogComment}.
 */
@Service
@RequiredArgsConstructor
public class BlogCommentService {

    /** A person writes well under this a minute; a script or a stuck retry loop does not. */
    static final int MAX_COMMENTS_PER_WINDOW = 10;
    static final Duration COMMENT_WINDOW = Duration.ofMinutes(1);

    static final int MAX_PAGE_SIZE = 50;

    private final UserDirectory userDirectory;
    private final PublicProfileReader publicProfileReader;
    private final BlogReadRule readRule;
    private final BlogPostRepository postRepo;
    private final BlogCommentRepository commentRepo;
    private final UserRateLimiter rateLimiter;
    private final Clock clock;

    /**
     * Oldest first. Everyone's visible comments, plus the caller's own in any status - the only way an author finds one
     * that was hidden or removed - each with its status.
     */
    @Transactional(readOnly = true)
    public Page<BlogCommentResult> list(UUID postId, Pageable page) {
        UUID me = userDirectory.requireCurrentUserId();
        postRepo.findById(postId).filter(post -> readRule.canRead(post, me)).orElseThrow(() -> postNotFound(postId));

        Pageable oldestFirst = PageRequest.of(page.getPageNumber(),
                Math.max(1, Math.min(page.getPageSize(), MAX_PAGE_SIZE)), Sort.by("createdAt", "id"));
        Page<BlogComment> comments = commentRepo.findVisible(postId, me, oldestFirst);

        // One call for the whole page. A null author is a person who erased their account: no profile to look up.
        Set<UUID> authorIds = comments.stream().map(BlogComment::getAuthorId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, PublicProfile> profiles = authorIds.isEmpty() ? Map.of() : publicProfileReader.profiles(authorIds);
        return comments.map(comment -> result(comment, profiles, me));
    }

    @Transactional
    public BlogCommentResult create(UUID postId, SaveCommentCommand command) {
        UUID me = userDirectory.requireCurrentUserId();
        rateLimiter.check(me, "blog-comment", MAX_COMMENTS_PER_WINDOW, COMMENT_WINDOW);

        BlogPost post = postRepo.findById(postId).filter(found -> readRule.canRead(found, me))
                .orElseThrow(() -> postNotFound(postId));
        post.ensureOpenForInteraction();

        BlogComment comment = commentRepo.save(BlogComment.write(postId, me, command.body(), Instant.now(clock)));
        return result(comment, publicProfileReader.profiles(Set.of(me)), me);
    }

    @Transactional
    public BlogCommentResult update(UUID commentId, SaveCommentCommand command) {
        UUID me = userDirectory.requireCurrentUserId();
        // The first and only read of the comment, and it locks the row the way a moderator's action does.
        // Hibernate writes every column of a comment it updates, so an edit that had read the comment as
        // visible would write 'VISIBLE' back over a hide committed in between. Serialised, an edit after a
        // hide reads HIDDEN and is refused, and a hide after an edit hides the text as edited.
        BlogComment comment = commentRepo.findByIdForUpdate(commentId).orElseThrow(() -> commentNotFound(commentId));
        // The post's read rule applies to editing too: nobody keeps editing under a post that was hidden and that they
        // can no longer see. The answer is the comment's, not the post's: the comment is what was asked for.
        BlogPost post = postRepo.findById(comment.getPostId()).filter(found -> readRule.canRead(found, me))
                .orElseThrow(() -> commentNotFound(commentId));
        post.ensureOpenForInteraction();

        comment.edit(me, command.body(), Instant.now(clock));
        return result(comment, publicProfileReader.profiles(Set.of(me)), me);
    }

    /**
     * The author's, in every status, and also once the post has been hidden.
     * <p>
     * Locked like an edit: a delete that raced a moderator's action waits for it and then removes the row, whatever the
     * action was, and never fails on a row that changed under it. A moderator who comes after finds nothing to act on.
     */
    @Transactional
    public void delete(UUID commentId) {
        UUID me = userDirectory.requireCurrentUserId();
        BlogComment comment = commentRepo.findByIdForUpdate(commentId).orElseThrow(() -> commentNotFound(commentId));
        comment.ensureDeletableBy(me);
        commentRepo.delete(comment);
    }

    private static BlogCommentResult result(BlogComment comment, Map<UUID, PublicProfile> profiles, UUID me) {
        PublicProfile profile = comment.getAuthorId() == null ? null : profiles.get(comment.getAuthorId());
        BlogAuthorResult author = profile == null ? null
                : new BlogAuthorResult(profile.id(), profile.displayName(), profile.avatarUrl());
        return new BlogCommentResult(comment.getId(), comment.getPostId(), author, comment.getBody(),
                comment.getStatus(), comment.isEditableBy(me), comment.getCreatedAt(), comment.getEditedAt());
    }

    private static NotFoundException postNotFound(UUID postId) {
        return new NotFoundException("BLOG_POST_NOT_FOUND", "No post with id %s".formatted(postId));
    }

    private static NotFoundException commentNotFound(UUID commentId) {
        return new NotFoundException("BLOG_COMMENT_NOT_FOUND", "No comment with id %s".formatted(commentId));
    }
}
