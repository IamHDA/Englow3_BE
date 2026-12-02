package com.englow3.support.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.ratelimit.UserRateLimiter;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.support.dto.command.CreateSupportTicketCommand;
import com.englow3.support.entity.SupportTicket;
import com.englow3.support.repository.SupportTicketRepository;
import com.englow3.support.service.impl.SupportTicketServiceImpl;
import com.englow3.user.api.UserDirectory;

class SupportTicketServiceTest {
    private final UserDirectory users = mock(UserDirectory.class);
    private final SupportTicketRepository repo = mock(SupportTicketRepository.class);
    private final ObjectStorageClient storage = mock(ObjectStorageClient.class);
    private final UserRateLimiter limiter = mock(UserRateLimiter.class);
    private final TransactionTemplate tx = mock(TransactionTemplate.class);
    private final UUID me = UUID.randomUUID();
    private final SupportTicketServiceImpl service = new SupportTicketServiceImpl(users, repo, storage, limiter, tx,
            Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC));

    @BeforeEach
    void setup() {
        when(users.requireCurrentUserId()).thenReturn(me);
        ReflectionTestUtils.setField(service, "bucket", "private-support");
        doAnswer(call -> {
            call.<Consumer<TransactionStatus>> getArgument(0).accept(null);
            return null;
        }).when(tx).executeWithoutResult(any());
    }

    @Test
    void listsOnlyTheCurrentUsersTickets() {
        when(repo.findByReporterId(eq(me), any())).thenReturn(Page.empty());
        assertThat(service.mine(0, 20)).isEmpty();
        verify(repo).findByReporterId(eq(me), any());
        verify(repo, never()).findAll(any(org.springframework.data.domain.Pageable.class));
    }

    @Test
    void savesTicketWithoutStorageWhenThereIsNoScreenshot() {
        var result = service.create(new CreateSupportTicketCommand("Bug", "Description", null));
        assertThat(result.reporterId()).isEqualTo(me);
        assertThat(result.imageUrl()).isNull();
        verify(repo).saveAndFlush(any(SupportTicket.class));
        verifyNoInteractions(storage);
    }

    @Test
    void refusesInvalidUploadTypeOrSizeBeforeSigning() {
        assertThatThrownBy(() -> service.startImageUpload("image/svg+xml", 100))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.startImageUpload("image/png", 5242881))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(storage);
    }

    @Test
    void validatesTheImmutableCopyBeforeSaving() throws Exception {
        UUID image = UUID.randomUUID();
        when(storage.metadata(eq("private-support"), startsWith("tickets/")))
                .thenReturn(new ObjectStorageClient.StoredObjectMetadata(100, "image/png"));
        when(storage.header(anyString(), anyString(), anyInt()))
                .thenReturn(new byte[] { (byte) 137, 80, 78, 71, 13, 10, 26, 10 });
        when(storage.presignGet(anyString(), anyString(), any()))
                .thenReturn(URI.create("https://store.example.test/signed").toURL());
        var result = service.create(new CreateSupportTicketCommand("Bug", "Steps", image));
        var ordered = inOrder(storage, repo);
        ordered.verify(storage).copy(eq("private-support"), eq("incoming/" + me + "/" + image), startsWith("tickets/"));
        ordered.verify(storage).metadata(anyString(), startsWith("tickets/"));
        ordered.verify(storage).header(anyString(), startsWith("tickets/"), anyInt());
        ordered.verify(repo).saveAndFlush(any(SupportTicket.class));
        assertThat(result.imageUrl()).isEqualTo("https://store.example.test/signed");
    }

    @Test
    void rejectsFakeImageAndCleansItsCopyWithoutSaving() {
        when(storage.metadata(anyString(), anyString()))
                .thenReturn(new ObjectStorageClient.StoredObjectMetadata(100, "image/png"));
        when(storage.header(anyString(), anyString(), anyInt())).thenReturn(new byte[] { 1, 2, 3 });
        assertThatThrownBy(() -> service.create(new CreateSupportTicketCommand("Bug", "Steps", UUID.randomUUID())))
                .isInstanceOf(BadRequestException.class);
        verify(repo, never()).saveAndFlush(any());
        verify(storage).delete(eq("private-support"), startsWith("tickets/"));
    }

    @Test
    void cleansAcceptedImageIfPersistenceFails() {
        when(storage.metadata(anyString(), anyString()))
                .thenReturn(new ObjectStorageClient.StoredObjectMetadata(100, "image/png"));
        when(storage.header(anyString(), anyString(), anyInt()))
                .thenReturn(new byte[] { (byte) 137, 80, 78, 71, 13, 10, 26, 10 });
        when(repo.saveAndFlush(any())).thenThrow(new IllegalStateException("database unavailable"));
        assertThatThrownBy(() -> service.create(new CreateSupportTicketCommand("Bug", "Steps", UUID.randomUUID())))
                .isInstanceOf(IllegalStateException.class);
        verify(storage).delete(eq("private-support"), startsWith("tickets/"));
    }
}
