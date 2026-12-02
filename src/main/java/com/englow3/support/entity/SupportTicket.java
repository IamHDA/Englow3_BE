package com.englow3.support.entity;

import java.time.Instant;
import java.util.UUID;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.persistence.BasePersistedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;

@Entity
@Table(name = "support_tickets")
@Getter
public class SupportTicket extends BasePersistedEntity {
    @Column(name = "reporter_id", nullable = false, updatable = false)
    private UUID reporterId;
    @Column(nullable = false, length = 200, updatable = false)
    private String title;
    @Column(nullable = false, length = 10000, updatable = false)
    private String description;
    @Column(name = "image_key", length = 500, updatable = false)
    private String imageKey;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SupportTicketStatus status;
    @Column(length = 5000)
    private String response;
    @Column(name = "handled_by")
    private UUID handledBy;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Version
    private long version;

    protected SupportTicket() {
    }

    public static SupportTicket open(UUID id, UUID reporterId, String title, String description, String imageKey,
            Instant now) {
        SupportTicket ticket = new SupportTicket();
        ticket.id = id;
        ticket.reporterId = reporterId;
        ticket.title = required(title, 200);
        ticket.description = required(description, 10000);
        ticket.imageKey = imageKey;
        ticket.status = SupportTicketStatus.OPEN;
        ticket.createdAt = now;
        ticket.updatedAt = now;
        return ticket;
    }

    public void handle(SupportTicketStatus status, String response, long expectedVersion, UUID actor, Instant now) {
        if (version != expectedVersion)
            throw new ConflictException("SUPPORT_TICKET_CHANGED", "Ticket changed; reload before saving");
        if (status == null)
            throw new BadRequestException("SUPPORT_STATUS_REQUIRED", "A status is required");
        String note = response == null || response.isBlank() ? null : required(response, 5000);
        if (status == SupportTicketStatus.RESOLVED && note == null)
            throw new BadRequestException("SUPPORT_RESPONSE_REQUIRED", "A resolution must include a response");
        this.status = status;
        this.response = note;
        this.handledBy = actor;
        this.updatedAt = now;
    }

    private static String required(String value, int max) {
        if (value == null || value.isBlank() || value.strip().length() > max)
            throw new BadRequestException("SUPPORT_INVALID_TEXT",
                    "Text is required and must be within the length limit");
        return value.strip();
    }
}
