package com.englow3.blog.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.support.PageableExecutionUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import software.amazon.awssdk.services.s3.model.S3Exception;

import com.englow3.blog.dto.command.ListPostsCommand;
import com.englow3.blog.dto.command.SavePostCommand;
import com.englow3.blog.dto.projection.PostListFilter;
import com.englow3.blog.dto.result.BlogPostDetailResult;
import com.englow3.blog.dto.result.BlogPostSummaryResult;
import com.englow3.blog.dto.result.BlogTagCatalogue;
import com.englow3.blog.dto.result.BlogTagResult;
import com.englow3.blog.entity.BlogCertificate;
import com.englow3.blog.entity.BlogCommentStatus;
import com.englow3.blog.entity.BlogLevel;
import com.englow3.blog.entity.BlogPost;
import com.englow3.blog.entity.BlogPostImage;
import com.englow3.blog.entity.BlogPostSort;
import com.englow3.blog.entity.BlogPostStatus;
import com.englow3.blog.entity.BlogSkill;
import com.englow3.blog.entity.BlogTag;
import com.englow3.blog.helper.BlogImages;
import com.englow3.blog.helper.BlogMarkdown;
import com.englow3.blog.query.BlogPostListQuery;
import com.englow3.blog.repository.BlogCommentRepository;
import com.englow3.blog.repository.BlogPostImageRepository;
import com.englow3.blog.repository.BlogPostLikeRepository;
import com.englow3.blog.repository.BlogPostRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.ratelimit.UserRateLimiter;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.shared.storage.ObjectStorageClient.StoredObjectMetadata;
import com.englow3.user.api.PublicProfileReader;
import com.englow3.user.api.PublicProfileReader.PublicProfile;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class BlogPostService {

    static final int MAX_POSTS_PER_WINDOW = 5;
    static final Duration POST_WINDOW = Duration.ofMinutes(10);

    static final int MAX_UPDATES_PER_WINDOW = 20;
    static final Duration UPDATE_WINDOW = Duration.ofMinutes(10);

    static final int MAX_IMAGES_PER_POST = 10;
    static final int MIN_SEARCH_TERM_LENGTH = 2;
    static final int MAX_PAGE_SIZE = 50;

    private final UserDirectory userDirectory;
    private final PublicProfileReader publicProfileReader;
    private final BlogReadRule readRule;
    private final BlogPostRepository postRepo;
    private final BlogCommentRepository commentRepo;
    private final BlogPostImageRepository imageRepo;
    private final BlogPostLikeRepository likeRepo;
    private final BlogPostListQuery listQuery;
    private final BlogPostSummaries summaries;
    private final ObjectStorageClient objectStorage;
    private final BlogImageLinks imageLinks;
    private final UserRateLimiter rateLimiter;
    private final TransactionTemplate transactions;
    private final Clock clock;

    @Value("${app.storage.blog-bucket}")
    private String blogBucket;

    public BlogPostDetailResult create(SavePostCommand command) {
        // ------------- [1]. Within the posting rate limit -------------
        UUID me = userDirectory.requireCurrentUserId();
        rateLimiter.check(me, "blog-post", MAX_POSTS_PER_WINDOW, POST_WINDOW);

        // ------------- [2]. Tags and images the body references, all uploaded by this user -------------
        Set<BlogTag> tags = tagsOf(command);
        List<UUID> referenced = referencedImages(command.body());
        List<BlogPostImage> unattached = transactions.execute(tx -> checkImages(referenced, me, null));
        requireUploaded(unattached);

        // ------------- [3]. Publish and attach the images -------------
        UUID postId = transactions.execute(tx -> {
            BlogPost post = postRepo
                    .saveAndFlush(BlogPost.publish(me, command.title(), command.body(), tags, Instant.now(clock)));
            attach(post.getId(), unattached, me);
            return post.getId();
        });
        return transactions.execute(tx -> read(postId, me));
    }

    public BlogPostDetailResult update(UUID postId, SavePostCommand command) {
        // ------------- [1]. Within the edit rate limit -------------
        UUID me = userDirectory.requireCurrentUserId();
        rateLimiter.check(me, "blog-post-update", MAX_UPDATES_PER_WINDOW, UPDATE_WINDOW);

        // ------------- [2]. Tags and images the body references, at the version the editor loaded -------------
        Set<BlogTag> tags = tagsOf(command);
        List<UUID> referenced = referencedImages(command.body());
        List<BlogPostImage> unattached = transactions.execute(tx -> {
            requireCurrentVersion(readablePost(postId, me), command.expectedVersion());
            return checkImages(referenced, me, postId);
        });
        requireUploaded(unattached);

        // ------------- [3]. Edit, attach new images and drop the ones no longer referenced -------------
        List<String> removedKeys = transactions.execute(tx -> {
            BlogPost post = postRepo.findWithTagsById(postId).orElseThrow(() -> postNotFound(postId));
            requireCurrentVersion(post, command.expectedVersion());
            post.edit(me, command.title(), command.body(), tags, Instant.now(clock));

            List<BlogPostImage> before = imageRepo.findByPostId(postId);
            attach(postId, unattached, me);
            List<BlogPostImage> dropped = before.stream().filter(image -> !referenced.contains(image.getId())).toList();
            List<String> keys = dropped.stream().map(BlogPostImage::getObjectKey).toList();
            imageRepo.deleteAll(dropped);
            return keys;
        });
        // ------------- [4]. Delete dropped files once the edit is committed -------------
        deleteObjects(removedKeys);
        return transactions.execute(tx -> read(postId, me));
    }

    public void delete(UUID postId) {
        UUID me = userDirectory.requireCurrentUserId();

        List<String> keys = transactions.execute(tx -> {
            BlogPost post = postRepo.findByIdForUpdate(postId).filter(found -> readRule.canRead(found, me))
                    .orElseThrow(() -> postNotFound(postId));
            post.ensureDeletableBy(me);
            List<String> imageKeys = imageRepo.findKeysByPostId(postId);
            postRepo.delete(post);
            return imageKeys;
        });
        deleteObjects(keys);
    }

    @Transactional(readOnly = true)
    public BlogPostDetailResult get(UUID postId) {
        return read(postId, userDirectory.requireCurrentUserId());
    }

    @Transactional(readOnly = true)
    public Page<BlogPostSummaryResult> list(ListPostsCommand command, Pageable page) {
        UUID me = userDirectory.requireCurrentUserId();
        String titleTerm = titleTerm(command.q());

        int size = Math.max(1, Math.min(page.getPageSize(), MAX_PAGE_SIZE));
        Pageable pageable = PageRequest.of(page.getPageNumber(), size);
        int offset = (int) Math.min(pageable.getOffset(), Integer.MAX_VALUE);
        BlogPostSort sort = command.sort() == null ? BlogPostSort.NEWEST : command.sort();
        PostListFilter filter = new PostListFilter(me, titleTerm, command.skill(), command.level(),
                command.certificate(), command.authorId(), sort, size, offset);

        List<BlogPostSummaryResult> content = summaries.of(listQuery.list(filter));
        return PageableExecutionUtils.getPage(content, pageable, () -> listQuery.count(filter));
    }

    public BlogTagCatalogue tagCatalogue() {
        return new BlogTagCatalogue(names(BlogSkill.values()), names(BlogLevel.values()),
                names(BlogCertificate.values()));
    }

    private BlogPost readablePost(UUID postId, UUID me) {
        return postRepo.findWithTagsById(postId).filter(found -> readRule.canRead(found, me))
                .orElseThrow(() -> postNotFound(postId));
    }

    private BlogPostDetailResult read(UUID postId, UUID me) {
        BlogPost post = readablePost(postId, me);
        Map<UUID, PublicProfile> profiles = post.getAuthorId() == null ? Map.of()
                : publicProfileReader.profiles(Set.of(post.getAuthorId()));
        List<BlogTagResult> tags = BlogPostSummaries
                .sorted(post.getTags().stream().map(tag -> new BlogTagResult(tag.getKind(), tag.getValue())).toList());
        return new BlogPostDetailResult(post.getId(), post.getTitle(), post.getBody(),
                imageLinks.of(post.getId(), post.getBody()), BlogPostSummaries.authorOf(post.getAuthorId(), profiles),
                tags, post.getStatus(), post.getVersion(), likeRepo.countByIdPostId(postId),
                commentRepo.countByPostIdAndStatus(postId, BlogCommentStatus.VISIBLE),
                likeRepo.existsByIdPostIdAndIdUserId(postId, me), post.isEditableBy(me), post.isOpenForInteraction(),
                post.getCreatedAt(), post.getEditedAt(), moderationNote(post, me));
    }

    private static String moderationNote(BlogPost post, UUID me) {
        if (post.getStatus() == BlogPostStatus.PUBLISHED || !post.isAuthor(me)) {
            return null;
        }
        return post.getModerationNote();
    }

    private static String titleTerm(String q) {
        String trimmed = q == null ? "" : q.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() < MIN_SEARCH_TERM_LENGTH) {
            throw new BadRequestException("SEARCH_TERM_TOO_SHORT",
                    "Type at least %d characters to search".formatted(MIN_SEARCH_TERM_LENGTH));
        }
        return trimmed;
    }

    private static <E extends Enum<E>> List<String> names(E[] values) {
        return Arrays.stream(values).map(Enum::name).toList();
    }

    private static Set<BlogTag> tagsOf(SavePostCommand command) {
        return command.tags().stream().map(tag -> BlogTag.of(tag.kind(), tag.value()))
                .collect(Collectors.toCollection(HashSet::new));
    }

    private static List<UUID> referencedImages(String body) {
        List<UUID> references = BlogMarkdown.imageReferences(body);
        if (references.size() > MAX_IMAGES_PER_POST) {
            throw new BadRequestException("BLOG_TOO_MANY_IMAGES",
                    "A post may have at most %d images".formatted(MAX_IMAGES_PER_POST));
        }
        return references;
    }

    private List<BlogPostImage> checkImages(List<UUID> referenced, UUID me, UUID thisPostId) {
        if (referenced.isEmpty()) {
            return List.of();
        }
        List<BlogPostImage> images = imageRepo.findByIdIn(referenced);
        boolean allTheirs = images.size() == referenced.size()
                && images.stream().allMatch(image -> me.equals(image.getUploaderId())
                        && (image.getPostId() == null || image.getPostId().equals(thisPostId)));
        if (!allTheirs) {
            throw imageInvalid();
        }
        return images.stream().filter(image -> image.getPostId() == null).toList();
    }

    private void requireUploaded(List<BlogPostImage> unattached) {
        for (BlogPostImage image : unattached) {
            StoredObjectMetadata stored;
            try {
                stored = objectStorage.metadata(blogBucket, image.getObjectKey());
            } catch (S3Exception notThere) {
                if (notThere.statusCode() != 404) {
                    throw notThere;
                }
                throw new ConflictException("BLOG_IMAGE_NOT_UPLOADED",
                        "An image of this post has not been uploaded yet");
            }
            BlogImages.requireAccepted(image.getContentType(), stored.contentLength());
        }
    }

    private void attach(UUID postId, List<BlogPostImage> unattached, UUID me) {
        if (unattached.isEmpty()) {
            return;
        }
        List<UUID> ids = unattached.stream().map(BlogPostImage::getId).toList();
        if (imageRepo.attach(postId, ids, me) != ids.size()) {
            throw imageInvalid();
        }
    }

    private static void requireCurrentVersion(BlogPost post, Long expectedVersion) {
        if (expectedVersion == null || post.getVersion() != expectedVersion) {
            throw new ConflictException("BLOG_POST_STALE", "The post changed since you opened it");
        }
    }

    private void deleteObjects(Collection<String> keys) {
        for (String key : keys) {
            try {
                objectStorage.delete(blogBucket, key);
            } catch (RuntimeException failure) {
                log.warn("Could not remove the object {} of a blog image that is gone", key, failure);
            }
        }
    }

    private static BadRequestException imageInvalid() {
        return new BadRequestException("BLOG_IMAGE_INVALID", "An image in this post is not one of yours");
    }

    private static NotFoundException postNotFound(UUID postId) {
        return new NotFoundException("BLOG_POST_NOT_FOUND", "No post with id %s".formatted(postId));
    }
}
