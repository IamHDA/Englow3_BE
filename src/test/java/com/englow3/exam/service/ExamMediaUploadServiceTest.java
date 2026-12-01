package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import com.englow3.exam.service.impl.ExamMediaUploadServiceImpl;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.storage.ObjectStorageClient;

class ExamMediaUploadServiceTest {
    private final AdminExamService exams = mock(AdminExamService.class);
    private final ObjectStorageClient storage = mock(ObjectStorageClient.class);
    private final ExamMediaUploadService service = new ExamMediaUploadServiceImpl(exams, storage, "exams");
    private final UUID exam = UUID.randomUUID();

    private String source() {
        return exam + "/incoming/" + UUID.randomUUID() + ".mp3";
    }

    @Test
    void issuesSizeBoundedUploadForAnEditableOwnedDraft() throws Exception {
        when(storage.presignPut(eq("exams"), anyString(), eq("audio/mpeg"), eq(50L * 1024 * 1024),
                eq(Duration.ofMinutes(15)))).thenReturn(URI.create("https://storage.example/upload").toURL());
        var ticket = service.ticket(exam, "audio/mpeg", 50L * 1024 * 1024);
        assertThat(ticket.objectKey()).startsWith(exam + "/incoming/").endsWith(".mp3");
        verify(exams).requireMediaAccess(exam);
    }

    @Test
    void neverSignsForAnotherAuthorsOrLockedPaper() {
        doThrow(new ForbiddenException("CONTENT_NOT_OWNED", "Not owned")).when(exams).requireMediaAccess(exam);
        assertThatThrownBy(() -> service.ticket(exam, "image/png", 100)).isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(storage);
    }

    @Test
    void rejectsUnsupportedTypesAndOversizedImagesBeforeStorage() {
        assertThatThrownBy(() -> service.ticket(exam, "image/svg+xml", 100)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.ticket(exam, "image/png", 11L * 1024 * 1024))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.ticket(exam, "audio/mpeg", 50L * 1024 * 1024 + 1))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(storage);
    }

    @Test
    void refusesAnotherExamAndTraversalKeysWithoutReadingStorage() {
        for (String key : new String[] { UUID.randomUUID() + "/incoming/" + UUID.randomUUID() + ".mp3",
                exam + "/incoming/../file.mp3", exam + "/audios/" + UUID.randomUUID() + ".mp3" })
            assertThatThrownBy(() -> service.complete(exam, key)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(storage);
    }

    @Test
    void validatesTheImmutableCopyRatherThanTheOutstandingPutTarget() throws Exception {
        String source = source();
        var metadata = new ObjectStorageClient.StoredObjectMetadata(100, "audio/mpeg");
        when(storage.metadata(eq("exams"), anyString())).thenReturn(metadata);
        when(storage.header(eq("exams"), anyString(), eq(12)))
                .thenReturn("ID3sample1234".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        when(storage.presignGet(eq("exams"), anyString(), any()))
                .thenReturn(URI.create("https://storage.example/preview").toURL());
        var result = service.complete(exam, source);
        assertThat(result.objectKey()).startsWith(exam + "/audios/").isNotEqualTo(source);
        var order = inOrder(storage);
        order.verify(storage).metadata("exams", source);
        order.verify(storage).copy("exams", source, result.objectKey());
        order.verify(storage).metadata("exams", result.objectKey());
        order.verify(storage).header("exams", result.objectKey(), 12);
        verify(storage, never()).download(anyString(), anyString());
        verify(exams, times(2)).requireMediaAccess(exam);
        verify(storage).delete("exams", source);
    }

    @Test
    void rejectsSpoofedBytesAndRemovesBothTemporaryAndRejectedCopies() {
        String source = source();
        when(storage.metadata(eq("exams"), anyString()))
                .thenReturn(new ObjectStorageClient.StoredObjectMetadata(100, "audio/mpeg"));
        when(storage.header(eq("exams"), anyString(), eq(12)))
                .thenReturn("<html>unsafe".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        assertThatThrownBy(() -> service.complete(exam, source)).isInstanceOf(BadRequestException.class);
        verify(storage).delete("exams", source);
        verify(storage).delete(eq("exams"), startsWith(exam + "/audios/"));
        verify(storage, never()).presignGet(anyString(), anyString(), any());
    }

    @Test
    void catchesMetadataChangesWhileCopyingWithoutIssuingAPlayableUrl() {
        String source = source();
        when(storage.metadata(eq("exams"), anyString())).thenReturn(
                new ObjectStorageClient.StoredObjectMetadata(100, "audio/mpeg"),
                new ObjectStorageClient.StoredObjectMetadata(200, "audio/mpeg"));
        assertThatThrownBy(() -> service.complete(exam, source)).isInstanceOf(BadRequestException.class);
        verify(storage, never()).presignGet(anyString(), anyString(), any());
    }
}
