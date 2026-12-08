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

@Service
@RequiredArgsConstructor
public class BlogCommentService {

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

    @Transactional(readOnly = true)
    public Page<BlogCommentResult> list(UUID postId, Pageable page) {
        UUID me = userDirectory.requireCurrentUserId();
        postRepo.findById(postId).filter(post -> readRule.canRead(post, me)).orElseThrow(() -> postNotFound(postId));

        Pageable oldestFirst = PageRequest.of(page.getPageNumber(),
                Math.max(1, Math.min(page.getPageSize(), MAX_PAGE_SIZE)), Sort.by("createdAt", "id"));
        Page<BlogComment> comments = commentRepo.findVisible(postId, me, oldestFirst);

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
        BlogComment comment = commentRepo.findByIdForUpdate(commentId).orElseThrow(() -> commentNotFound(commentId));
        BlogPost post = postRepo.findById(comment.getPostId()).filter(found -> readRule.canRead(found, me))
                .orElseThrow(() -> commentNotFound(commentId));
        post.ensureOpenForInteraction();

        comment.edit(me, command.body(), Instant.now(clock));
        return result(comment, publicProfileReader.profiles(Set.of(me)), me);
    }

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
