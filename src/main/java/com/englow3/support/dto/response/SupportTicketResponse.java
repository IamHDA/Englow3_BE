package com.englow3.support.dto.response;

import java.time.Instant;
import java.util.UUID;
import io.swagger.v3.oas.annotations.media.Schema;
import com.englow3.support.entity.SupportTicketStatus;
import com.englow3.support.dto.result.SupportTicketResult;

public record SupportTicketResponse(UUID id, UUID reporterId, String title, String description,
        @Schema(nullable = true) String imageUrl, SupportTicketStatus status, @Schema(nullable = true) String response,
        @Schema(nullable = true) UUID handledBy, Instant createdAt, Instant updatedAt, long version) {
    public static SupportTicketResponse from(SupportTicketResult r) {
        return new SupportTicketResponse(r.id(), r.reporterId(), r.title(), r.description(), r.imageUrl(), r.status(),
                r.response(), r.handledBy(), r.createdAt(), r.updatedAt(), r.version());
    }
}
