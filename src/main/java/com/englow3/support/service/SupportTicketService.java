package com.englow3.support.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.ratelimit.UserRateLimiter;
import com.englow3.shared.security.Roles;
import com.englow3.shared.storage.ImageFileHeader;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.support.dto.command.CreateSupportTicketCommand;
import com.englow3.support.dto.command.HandleSupportTicketCommand;
import com.englow3.support.dto.result.SupportImageUploadResult;
import com.englow3.support.dto.result.SupportTicketResult;
import com.englow3.support.entity.SupportTicket;
import com.englow3.support.entity.SupportTicketStatus;
import com.englow3.support.repository.SupportTicketRepository;
import com.englow3.user.api.UserDirectory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

@Service
@RequiredArgsConstructor
@Slf4j
public class SupportTicketService {
    static final int MAX_UPLOADS_PER_WINDOW = 20;
    static final Duration UPLOAD_WINDOW = Duration.ofHours(1);
    static final int MAX_TICKETS_PER_WINDOW = 10;
    static final Duration TICKET_WINDOW = Duration.ofHours(1);
    private static final Duration URL_TTL = Duration.ofMinutes(10);
    private final UserDirectory userDirectory;
    private final SupportTicketRepository ticketRepo;
    private final ObjectStorageClient storage;
    private final UserRateLimiter rateLimiter;
    private final TransactionTemplate transactions;
    private final Clock clock;
    @Value("${app.storage.support-bucket:englow3-support}")
    private String bucket;

    public SupportImageUploadResult startImageUpload(String contentType, long contentLength) {
        validateImage(contentType, contentLength);
        UUID me = userDirectory.requireCurrentUserId();
        rateLimiter.check(me, "support-upload", MAX_UPLOADS_PER_WINDOW, UPLOAD_WINDOW);
        UUID imageId = UUID.randomUUID();
        return new SupportImageUploadResult(imageId,
                storage.presignPut(bucket, incoming(me, imageId), contentType, contentLength, URL_TTL).toString(),
                contentType);
    }

    public SupportTicketResult create(CreateSupportTicketCommand command) {
        // ------------- [1]. Rate-limit new tickets -------------
        UUID me = userDirectory.requireCurrentUserId();
        rateLimiter.check(me, "support-create", MAX_TICKETS_PER_WINDOW, TICKET_WINDOW);
        // ------------- [2]. Open the ticket -------------
        UUID id = UUID.randomUUID();
        String imageKey = command.imageId() == null ? null : "tickets/" + id + "/screenshot";
        SupportTicket ticket = SupportTicket.open(id, me, command.title(), command.description(), imageKey,
                Instant.now(clock));
        // ------------- [3]. Move the screenshot into place and check it is a real image -------------
        if (imageKey != null) {
            try {
                storage.copy(bucket, incoming(me, command.imageId()), imageKey);
                var metadata = storage.metadata(bucket, imageKey);
                validateImage(metadata.contentType(), metadata.contentLength());
                if (!ImageFileHeader.matches(storage.header(bucket, imageKey, ImageFileHeader.LENGTH),
                        metadata.contentType()))
                    throw new BadRequestException("SUPPORT_INVALID_IMAGE", "Image contents do not match its type");
            } catch (RuntimeException failure) {
                removeImage(imageKey);
                if (failure instanceof NoSuchKeyException)
                    throw new BadRequestException("SUPPORT_IMAGE_MISSING", "Upload the screenshot before submitting");
                throw failure;
            }
        }
        // ------------- [4]. Save the ticket, removing the screenshot if that fails -------------
        try {
            transactions.executeWithoutResult(tx -> ticketRepo.saveAndFlush(ticket));
        } catch (RuntimeException failure) {
            if (imageKey != null)
                removeImage(imageKey);
            throw failure;
        }
        // ------------- [5]. Remove the uploaded original -------------
        if (command.imageId() != null)
            removeImage(incoming(me, command.imageId()));
        return result(ticket);
    }

    @Transactional(readOnly = true)
    public Page<SupportTicketResult> mine(int page, int size) {
        return ticketRepo.findByReporterId(userDirectory.requireCurrentUserId(), page(page, size)).map(this::result);
    }

    @PreAuthorize(Roles.BACK_OFFICE)
    @Transactional(readOnly = true)
    public Page<SupportTicketResult> queue(SupportTicketStatus status, int page, int size) {
        return (status == null ? ticketRepo.findAll(page(page, size))
                : ticketRepo.findByStatus(status, page(page, size))).map(this::result);
    }

    @PreAuthorize(Roles.BACK_OFFICE)
    @Transactional
    public SupportTicketResult handle(UUID id, HandleSupportTicketCommand command) {
        SupportTicket ticket = ticketRepo.findById(id)
                .orElseThrow(() -> new NotFoundException("SUPPORT_TICKET_NOT_FOUND", "Ticket not found"));
        ticket.handle(command.status(), command.response(), command.version(), userDirectory.requireCurrentUserId(),
                Instant.now(clock));
        ticketRepo.flush();
        return result(ticket);
    }

    private SupportTicketResult result(SupportTicket t) {
        return new SupportTicketResult(t.getId(), t.getReporterId(), t.getTitle(), t.getDescription(),
                t.getImageKey() == null ? null : storage.presignGet(bucket, t.getImageKey(), URL_TTL).toString(),
                t.getStatus(), t.getResponse(), t.getHandledBy(), t.getCreatedAt(), t.getUpdatedAt(), t.getVersion());
    }

    private static Pageable page(int page, int size) {
        if (page < 0 || size < 1 || size > 50)
            throw new BadRequestException("SUPPORT_INVALID_PAGE", "Page must be nonnegative and size between 1 and 50");
        return PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
    }

    private static void validateImage(String type, long size) {
        if (type == null || ImageFileHeader.uploadExtension(type) == null || size <= 0
                || size > ImageFileHeader.MAX_UPLOAD_BYTES)
            throw new BadRequestException("SUPPORT_INVALID_IMAGE", "Use a PNG, JPEG or WebP image of at most 5 MB");
    }

    private static String incoming(UUID owner, UUID imageId) {
        return "incoming/" + owner + "/" + imageId;
    }

    private void removeImage(String key) {
        try {
            storage.delete(bucket, key);
        } catch (RuntimeException failure) {
            log.warn("Could not clean up support image {}", key);
        }
    }
}
