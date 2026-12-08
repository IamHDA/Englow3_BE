package com.englow3.blog.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.blog.dto.command.ReportContentCommand;
import com.englow3.blog.dto.result.BlogReportResult;
import com.englow3.blog.dto.result.ReportOutcome;
import com.englow3.blog.entity.BlogComment;
import com.englow3.blog.entity.BlogCommentStatus;
import com.englow3.blog.entity.BlogPost;
import com.englow3.blog.entity.BlogReport;
import com.englow3.blog.entity.BlogReportStatus;
import com.englow3.blog.entity.BlogTargetType;
import com.englow3.blog.repository.BlogCommentRepository;
import com.englow3.blog.repository.BlogPostRepository;
import com.englow3.blog.repository.BlogReportRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.ratelimit.UserRateLimiter;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class BlogReportService {

    static final int MAX_REPORTS_PER_WINDOW = 10;
    static final Duration REPORT_WINDOW = Duration.ofHours(1);

    private final UserDirectory userDirectory;
    private final BlogReadRule readRule;
    private final BlogPostRepository postRepo;
    private final BlogCommentRepository commentRepo;
    private final BlogReportRepository reportRepo;
    private final UserRateLimiter rateLimiter;
    private final Clock clock;

    @Transactional
    public ReportOutcome reportPost(UUID postId, ReportContentCommand command) {
        UUID me = userDirectory.requireCurrentUserId();
        rateLimiter.check(me, "blog-report", MAX_REPORTS_PER_WINDOW, REPORT_WINDOW);

        BlogPost post = postRepo.findById(postId).filter(found -> readRule.canRead(found, me)).orElseThrow(
                () -> new NotFoundException("BLOG_POST_NOT_FOUND", "No post with id %s".formatted(postId)));
        if (post.isAuthor(me)) {
            throw new BadRequestException("BLOG_REPORT_OWN_CONTENT", "You cannot report your own post");
        }
        post.ensureReportable();
        return file(me, BlogTargetType.POST, postId, command);
    }

    @Transactional
    public ReportOutcome reportComment(UUID commentId, ReportContentCommand command) {
        UUID me = userDirectory.requireCurrentUserId();
        rateLimiter.check(me, "blog-report", MAX_REPORTS_PER_WINDOW, REPORT_WINDOW);

        BlogComment comment = commentRepo.findById(commentId)
                .filter(found -> found.getStatus() == BlogCommentStatus.VISIBLE).filter(found -> canRead(found, me))
                .orElseThrow(() -> new NotFoundException("BLOG_COMMENT_NOT_FOUND",
                        "No comment with id %s".formatted(commentId)));
        if (comment.isAuthor(me)) {
            throw new BadRequestException("BLOG_REPORT_OWN_CONTENT", "You cannot report your own comment");
        }
        return file(me, BlogTargetType.COMMENT, commentId, command);
    }

    private boolean canRead(BlogComment comment, UUID me) {
        return postRepo.findById(comment.getPostId()).filter(post -> readRule.canRead(post, me)).isPresent();
    }

    private ReportOutcome file(UUID me, BlogTargetType type, UUID targetId, ReportContentCommand command) {
        Instant now = Instant.now(clock);
        BlogReport report = BlogReport.open(me, type, targetId, command.reason(), command.detail(), now);
        int inserted = reportRepo.insertIfAbsent(report.getId(), me, type.name(), targetId, report.getReason().name(),
                report.getDetail(), now);
        BlogReport open = reportRepo
                .findByReporterIdAndTargetTypeAndTargetIdAndStatus(me, type, targetId, BlogReportStatus.OPEN)
                .orElseThrow(() -> new ConflictException("BLOG_REPORT_CLOSED",
                        "The report you had open was closed a moment ago; report again"));
        return new ReportOutcome(result(open), inserted == 1);
    }

    private static BlogReportResult result(BlogReport report) {
        return new BlogReportResult(report.getId(), report.getTargetType(), report.getTargetId(), report.getReason(),
                report.getDetail(), report.getStatus(), report.getCreatedAt());
    }
}
