package com.englow3.support.dto.result;

import java.time.Instant;
import java.util.UUID;
import com.englow3.support.entity.SupportTicketStatus;

public record SupportTicketResult(UUID id, UUID reporterId, String title, String description, String imageUrl,
        SupportTicketStatus status, String response, UUID handledBy, Instant createdAt, Instant updatedAt,
        long version) {
}
