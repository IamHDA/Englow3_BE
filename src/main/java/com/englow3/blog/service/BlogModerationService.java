package com.englow3.blog.service;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.support.PageableExecutionUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.blog.dto.command.ModerationActionCommand;
import com.englow3.blog.dto.command.ModerationQueueFilter;
import com.englow3.blog.dto.projection.QueueRow;
import com.englow3.blog.dto.projection.TargetPreviewRow;
import com.englow3.blog.dto.result.BlogAuthorResult;
import com.englow3.blog.dto.result.BlogTagResult;
import com.englow3.blog.dto.result.ModerationQueueItemResult;
import com.englow3.blog.dto.result.ModerationTargetResult;
import com.englow3.blog.entity.BlogComment;
import com.englow3.blog.entity.BlogModerationActionType;
import com.englow3.blog.entity.BlogPost;
import com.englow3.blog.entity.BlogQueueSort;
import com.englow3.blog.entity.BlogReport;
import com.englow3.blog.entity.BlogReportStatus;
import com.englow3.blog.entity.BlogTargetType;
import com.englow3.blog.helper.BlogMarkdown;
import com.englow3.blog.helper.ModerationReason;
import com.englow3.blog.query.BlogModerationQueueQuery;
import com.englow3.blog.repository.BlogCommentRepository;
import com.englow3.blog.repository.BlogPostRepository;
import com.englow3.blog.repository.BlogReportRepository;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.PublicProfileReader;
import com.englow3.user.api.PublicProfileReader.PublicProfile;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class BlogModerationService {

    static final int MAX_PAGE_SIZE = 50;

    static final int COMMENT_EXCERPT_LENGTH = 200;

    private static final String ELLIPSIS = "…";
    private static final String DELETED = "DELETED";

    private final UserDirectory userDirectory;
    private final PublicProfileReader publicProfileReader;
    private final BlogPostRepository postRepo;
    private final BlogCommentRepository commentRepo;
    private final BlogReportRepository reportRepo;
    private final BlogModerationQueueQuery queueQuery;
    private final BlogImageLinks imageLinks;
    private final Clock clock;

    private record TargetKey(BlogTargetType type, UUID id) {
    }

    private record Loaded(String status, UUID authorId, ModerationTargetResult.Content content) {
    }

    @Transactional(readOnly = true)
    public Page<ModerationQueueItemResult> queue(ModerationQueueFilter filter, Pageable page) {
        // ------------- [1]. Page and sort -------------
        Pageable pageable = PageRequest.of(page.getPageNumber(), pageSize(page));
        int offset = (int) Math.min(pageable.getOffset(), Integer.MAX_VALUE);
        BlogQueueSort sort = filter.sort() == null ? BlogQueueSort.OLDEST : filter.sort();

        // ------------- [2]. Reported targets with previews and author profiles -------------
        List<QueueRow> rows = queueQuery.queue(filter.type(), sort, pageable.getPageSize(), offset);
        Map<TargetKey, TargetPreviewRow> previews = previewsOf(rows);
        Set<UUID> authorIds = previews.values().stream().map(TargetPreviewRow::authorId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, PublicProfile> profiles = profilesOf(authorIds);

        // ------------- [3]. One queue item per target -------------
        List<ModerationQueueItemResult> content = rows.stream()
                .map(row -> queueItem(row, previews.get(new TargetKey(row.targetType(), row.targetId())), profiles))
                .toList();
        return PageableExecutionUtils.getPage(content, pageable, () -> queueQuery.count(filter.type()));
    }

    private Map<TargetKey, TargetPreviewRow> previewsOf(List<QueueRow> rows) {
        Set<UUID> postIds = idsOf(rows, BlogTargetType.POST);
        Set<UUID> commentIds = idsOf(rows, BlogTargetType.COMMENT);
        return queueQuery.previews(postIds, commentIds).stream()
                .collect(Collectors.toMap(row -> new TargetKey(row.targetType(), row.id()), Function.identity()));
    }

    private static Set<UUID> idsOf(List<QueueRow> rows, BlogTargetType type) {
        return rows.stream().filter(row -> row.targetType() == type).map(QueueRow::targetId)
                .collect(Collectors.toSet());
    }

    private static ModerationQueueItemResult queueItem(QueueRow row, TargetPreviewRow preview,
            Map<UUID, PublicProfile> profiles) {
        if (preview == null) {
            return new ModerationQueueItemResult(row.targetType(), row.targetId(), null, null, null, DELETED,
                    row.openReports(), row.reasons(), row.firstReportedAt(), row.lastReportedAt());
        }
        String excerpt = row.targetType() == BlogTargetType.POST ? BlogMarkdown.excerpt(preview.bodyHead())
                : commentExcerpt(preview.bodyHead());
        return new ModerationQueueItemResult(row.targetType(), row.targetId(), preview.title(), excerpt,
                authorOf(preview.authorId(), profiles), preview.status(), row.openReports(), row.reasons(),
                row.firstReportedAt(), row.lastReportedAt());
    }

    static String commentExcerpt(String body) {
        String text = body.strip();
        if (text.length() <= COMMENT_EXCERPT_LENGTH) {
            return text;
        }
        int end = COMMENT_EXCERPT_LENGTH - ELLIPSIS.length();
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end).stripTrailing() + ELLIPSIS;
    }

    @Transactional(readOnly = true)
    public ModerationTargetResult target(BlogTargetType type, UUID targetId) {
        return describe(type, targetId);
    }

    private ModerationTargetResult describe(BlogTargetType type, UUID targetId) {
        // ------------- [1]. The target and its reports; with neither, there is nothing to show -------------
        Optional<Loaded> loaded = load(type, targetId);
        List<BlogReport> reports = reportRepo.findByTargetTypeAndTargetIdOrderByCreatedAtDescIdDesc(type, targetId);
        if (loaded.isEmpty() && reports.isEmpty()) {
            throw targetNotFound(type, targetId);
        }

        // ------------- [2]. Profiles of the author and every reporter -------------
        Set<UUID> personIds = new HashSet<>();
        loaded.map(Loaded::authorId).ifPresent(personIds::add);
        reports.forEach(report -> personIds.add(report.getReporterId()));
        personIds.remove(null);
        Map<UUID, PublicProfile> profiles = profilesOf(personIds);

        // ------------- [3]. Assemble; a deleted target still shows its reports -------------
        List<ModerationTargetResult.Report> reportResults = reports.stream()
                .map(report -> new ModerationTargetResult.Report(report.getId(),
                        authorOf(report.getReporterId(), profiles), report.getReason(), report.getDetail(),
                        report.getStatus(), report.getResolutionNote(), report.getCreatedAt(), report.getResolvedAt()))
                .toList();
        return new ModerationTargetResult(type, targetId, loaded.map(Loaded::status).orElse(DELETED),
                loaded.map(Loaded::content).orElse(null),
                loaded.map(found -> authorOf(found.authorId(), profiles)).orElse(null), reportResults);
    }

    private Optional<Loaded> load(BlogTargetType type, UUID targetId) {
        return switch (type) {
            case POST -> postRepo.findWithTagsById(targetId).map(this::loaded);
            case COMMENT -> commentRepo.findById(targetId).map(this::loaded);
        };
    }

    private Loaded loaded(BlogPost post) {
        List<BlogTagResult> tags = post.getTags().stream().map(tag -> new BlogTagResult(tag.getKind(), tag.getValue()))
                .sorted(BlogTagResult.DISPLAY_ORDER).toList();
        return new Loaded(post.getStatus().name(), post.getAuthorId(),
                new ModerationTargetResult.Content(post.getTitle(), post.getBody(),
                        imageLinks.of(post.getId(), post.getBody()), tags, null, post.getCreatedAt()));
    }

    private Loaded loaded(BlogComment comment) {
        String postTitle = postRepo.findById(comment.getPostId()).map(BlogPost::getTitle).orElse(null);
        return new Loaded(comment.getStatus().name(), comment.getAuthorId(), new ModerationTargetResult.Content(
                postTitle, comment.getBody(), List.of(), List.of(), comment.getPostId(), comment.getCreatedAt()));
    }

    @Transactional
    public ModerationTargetResult act(BlogTargetType type, UUID targetId, ModerationActionCommand command) {
        UUID me = userDirectory.requireCurrentUserId();
        String reason = ModerationReason.valid(command.reason());
        requireNotOwnContent(type, targetId, me);

        Instant now = Instant.now(clock);
        if (command.action() == BlogModerationActionType.DISMISS) {
            dismiss(type, targetId, reason, me, now);
        } else {
            change(command.action(), type, targetId, reason, me, now);
        }
        return describe(type, targetId);
    }

    private void requireNotOwnContent(BlogTargetType type, UUID targetId, UUID me) {
        boolean own = switch (type) {
            case POST -> postRepo.existsByIdAndAuthorId(targetId, me);
            case COMMENT -> commentRepo.existsByIdAndAuthorId(targetId, me);
        };
        if (own) {
            throw new ForbiddenException("BLOG_MODERATION_OWN_CONTENT",
                    "Another moderator has to review your own content");
        }
    }

    private void change(BlogModerationActionType action, BlogTargetType type, UUID targetId, String reason, UUID me,
            Instant now) {
        lockAndApply(action, type, targetId, reason, now);
        if (action != BlogModerationActionType.RESTORE) {
            reportRepo.closeOpen(type, targetId, BlogReportStatus.RESOLVED, me, reason, now);
        }
    }

    private void lockAndApply(BlogModerationActionType action, BlogTargetType type, UUID targetId, String reason,
            Instant now) {
        switch (type) {
            case POST -> {
                BlogPost post = postRepo.findByIdForUpdate(targetId).orElseThrow(() -> targetNotFound(type, targetId));
                switch (action) {
                    case HIDE -> post.hide(reason, now);
                    case RESTORE -> post.restore(now);
                    case REMOVE -> post.remove(reason, now);
                    case DISMISS -> throw dismissIsNotAChange();
                }
            }
            case COMMENT -> {
                BlogComment comment = commentRepo.findByIdForUpdate(targetId)
                        .orElseThrow(() -> targetNotFound(type, targetId));
                switch (action) {
                    case HIDE -> comment.hide();
                    case RESTORE -> comment.restore();
                    case REMOVE -> comment.remove();
                    case DISMISS -> throw dismissIsNotAChange();
                }
            }
        }
    }

    private void dismiss(BlogTargetType type, UUID targetId, String reason, UUID me, Instant now) {
        if (reportRepo.closeOpen(type, targetId, BlogReportStatus.DISMISSED, me, reason, now) == 0) {
            throw noOpenReports();
        }
    }

    private static int pageSize(Pageable page) {
        return Math.max(1, Math.min(page.getPageSize(), MAX_PAGE_SIZE));
    }

    private Map<UUID, PublicProfile> profilesOf(Set<UUID> ids) {
        return ids.isEmpty() ? Map.of() : publicProfileReader.profiles(ids);
    }

    private static BlogAuthorResult authorOf(UUID personId, Map<UUID, PublicProfile> profiles) {
        PublicProfile profile = personId == null ? null : profiles.get(personId);
        return profile == null ? null : new BlogAuthorResult(profile.id(), profile.displayName(), profile.avatarUrl());
    }

    private static NotFoundException targetNotFound(BlogTargetType type, UUID targetId) {
        return new NotFoundException("BLOG_TARGET_NOT_FOUND",
                "No %s with id %s".formatted(type.name().toLowerCase(Locale.ROOT), targetId));
    }

    private static ConflictException noOpenReports() {
        return new ConflictException("BLOG_NO_OPEN_REPORTS", "There are no open reports to dismiss");
    }

    private static IllegalStateException dismissIsNotAChange() {
        return new IllegalStateException("Dismissing reports does not change the content");
    }
}
