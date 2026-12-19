package com.englow3.support.entity;

import static org.assertj.core.api.Assertions.*;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;

class SupportTicketTest {
    private final Instant now = Instant.parse("2026-12-02T00:00:00Z");

    private SupportTicket ticket() {
        return SupportTicket.open(UUID.randomUUID(), UUID.randomUUID(), " A bug ", " Steps to reproduce ", null, now);
    }

    @Test
    void opensWithTrimmedTextAndNoResponse() {
        var t = ticket();
        assertThat(t.getTitle()).isEqualTo("A bug");
        assertThat(t.getDescription()).isEqualTo("Steps to reproduce");
        assertThat(t.getStatus()).isEqualTo(SupportTicketStatus.OPEN);
        assertThat(t.getResponse()).isNull();
    }

    @Test
    void rejectsBlankOrOversizedText() {
        assertThatThrownBy(() -> SupportTicket.open(UUID.randomUUID(), UUID.randomUUID(), " ", "body", null, now))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(
                () -> SupportTicket.open(UUID.randomUUID(), UUID.randomUUID(), "x".repeat(201), "body", null, now))
                        .isInstanceOf(BadRequestException.class);
    }

    @Test
    void requiresResponseToResolveAndPreservesStateOnFailure() {
        var t = ticket();
        assertThatThrownBy(() -> t.respond(SupportTicketStatus.RESOLVED, " ", 0, UUID.randomUUID(), now))
                .isInstanceOf(BadRequestException.class);
        assertThat(t.getStatus()).isEqualTo(SupportTicketStatus.OPEN);
    }

    @Test
    void recordsHandlerAndRejectsStaleEdits() {
        var t = ticket();
        var actor = UUID.randomUUID();
        t.respond(SupportTicketStatus.RESOLVED, " Fixed ", 0, actor, now.plusSeconds(1));
        assertThat(t.getResponse()).isEqualTo("Fixed");
        assertThat(t.getHandledBy()).isEqualTo(actor);
        assertThatThrownBy(() -> t.respond(SupportTicketStatus.CLOSED, null, 9, actor, now))
                .isInstanceOf(ConflictException.class);
        assertThat(t.getStatus()).isEqualTo(SupportTicketStatus.RESOLVED);
    }
}
