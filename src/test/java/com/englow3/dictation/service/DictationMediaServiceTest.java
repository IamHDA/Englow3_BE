package com.englow3.dictation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.user.api.UserDirectory;

/** What is dictation's own here: its place in the bucket, its error codes, and whose folder the file goes in. */
class DictationMediaServiceTest {
    private final ObjectStorageClient storage = mock(ObjectStorageClient.class);
    private final UserDirectory users = mock(UserDirectory.class);
    private final DictationMediaService service = new DictationMediaService(storage, users, "learning");

    @Test
    void storesAudioUnderTheAuthenticatedAuthorInDictationsFolder() throws Exception {
        UUID author = UUID.randomUUID();
        when(users.requireCurrentUserId()).thenReturn(author);
        when(storage.presignGet(eq("learning"), anyString(), eq(Duration.ofHours(1))))
                .thenReturn(URI.create("http://localhost/audio.wav").toURL());
        byte[] bytes = "RIFF1234WAVEdata".getBytes(StandardCharsets.US_ASCII);

        var result = service.upload(new ByteArrayInputStream(bytes), bytes.length, "audio/wav");

        assertThat(result.objectKey()).startsWith("dictation/authoring/" + author + "/").endsWith(".wav");
        assertThat(result.url()).isEqualTo("http://localhost/audio.wav");
        verify(storage).upload(eq("learning"), eq(result.objectKey()), any(InputStream.class), eq((long) bytes.length),
                eq("audio/wav"));
    }

    @Test
    void refusesWithDictationErrorCodes() {
        assertThatThrownBy(() -> service.upload(new ByteArrayInputStream(new byte[20]), 20, "image/png"))
                .isInstanceOfSatisfying(BadRequestException.class,
                        e -> assertThat(e.getCode()).isEqualTo("DICTATION_MEDIA_INVALID"));
    }
}
