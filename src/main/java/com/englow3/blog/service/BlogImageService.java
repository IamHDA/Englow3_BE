package com.englow3.blog.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.englow3.blog.dto.command.StartImageUploadCommand;
import com.englow3.blog.dto.result.BlogImageUploadTicket;
import com.englow3.blog.entity.BlogPostImage;
import com.englow3.blog.helper.BlogImages;
import com.englow3.blog.repository.BlogPostImageRepository;
import com.englow3.shared.ratelimit.UserRateLimiter;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class BlogImageService {

    static final int MAX_STARTS_PER_WINDOW = 20;
    static final Duration START_WINDOW = Duration.ofMinutes(10);

    static final Duration UNATTACHED_IMAGE_AGE = Duration.ofHours(24);

    private final UserDirectory userDirectory;
    private final BlogPostImageRepository imageRepo;
    private final ObjectStorageClient objectStorage;
    private final UserRateLimiter rateLimiter;
    private final TransactionTemplate transactions;
    private final Clock clock;

    @Value("${app.storage.blog-bucket}")
    private String blogBucket;

    @Value("${app.storage.blog-upload-url-ttl:PT10M}")
    private Duration uploadUrlTtl;

    @Transactional
    public BlogImageUploadTicket startUpload(StartImageUploadCommand command) {
        // ------------- [1]. An accepted image type and size, within the upload rate limit -------------
        BlogImages.requireAccepted(command.contentType(), command.contentLength());

        UUID me = userDirectory.requireCurrentUserId();
        rateLimiter.check(me, "blog-image-upload", MAX_STARTS_PER_WINDOW, START_WINDOW);

        // ------------- [2]. Record the image, then hand out a signed upload link -------------
        UUID imageId = UUID.randomUUID();
        String objectKey = BlogImages.objectKey(me, imageId, command.contentType());
        imageRepo.save(BlogPostImage.issue(imageId, me, objectKey, command.contentType(), (int) command.contentLength(),
                Instant.now(clock)));
        String uploadUrl = objectStorage
                .presignPut(blogBucket, objectKey, command.contentType(), command.contentLength(), uploadUrlTtl)
                .toString();

        return new BlogImageUploadTicket(imageId, uploadUrl, command.contentType(), uploadUrlTtl.getSeconds(),
                "blog-image:" + imageId);
    }

    public int removeUnattached() {
        // ------------- [1]. Images never attached to a post, older than the cutoff -------------
        Instant cutoff = Instant.now(clock).minus(UNATTACHED_IMAGE_AGE);
        int removed = 0;
        while (true) {
            List<BlogPostImage> stale = imageRepo.findTop100ByPostIdIsNullAndCreatedAtBeforeOrderByCreatedAtAsc(cutoff);
            int removedInBatch = 0;
            // ------------- [2]. Delete each row that is still unattached, then its stored file -------------
            for (BlogPostImage image : stale) {
                Integer deleted = transactions.execute(tx -> imageRepo.deleteIfUnattached(image.getId()));
                if (deleted == null || deleted == 0) {
                    continue;
                }
                removedInBatch++;
                try {
                    objectStorage.delete(blogBucket, image.getObjectKey());
                } catch (RuntimeException failure) {
                    log.warn("Could not remove the object of unattached blog image {}", image.getId(), failure);
                }
            }
            // ------------- [3]. Repeat until a batch removes nothing -------------
            removed += removedInBatch;
            if (removedInBatch == 0) {
                return removed;
            }
        }
    }
}
