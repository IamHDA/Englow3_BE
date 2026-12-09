package com.englow3.shared.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.englow3.shared.error.BadRequestException;

class AuthoringAudioUploaderTest {

    private static final byte[] WAV = "RIFF1234WAVEdata".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] MP3 = { 'I', 'D', '3', 4, 0, 0, 0, 0, 0, 0, 0, 0, 'a', 'u', 'd', 'i', 'o' };
    private static final long TWELVE_MIB = 12L * 1024 * 1024;

    private final ObjectStorageClient storage = mock(ObjectStorageClient.class);
    private final AuthoringAudioUploader uploader = new AuthoringAudioUploader(storage, "learning", "tests/authoring",
            "TEST_MEDIA");
    private final UUID owner = UUID.randomUUID();

    @SuppressWarnings("unchecked")
    private final Supplier<UUID> ownerId = mock(Supplier.class);

    private void signedUrl(String url) throws Exception {
        when(storage.presignGet(eq("learning"), anyString(), eq(Duration.ofHours(1))))
                .thenReturn(URI.create(url).toURL());
    }

    private static void assertInvalid(Runnable upload, String code, String message) {
        assertThatThrownBy(upload::run).isInstanceOfSatisfying(BadRequestException.class, e -> {
            assertThat(e.getCode()).isEqualTo(code);
            assertThat(e.getMessage()).isEqualTo(message);
        });
    }

    @Test
    void storesAWavUnderTheOwnersFolderAndSignsAnHourLongLink() throws Exception {
        when(ownerId.get()).thenReturn(owner);
        signedUrl("http://localhost/audio.wav");
        var sent = new AtomicReference<byte[]>();
        doAnswer(call -> {
            sent.set(call.<InputStream> getArgument(2).readAllBytes());
            return null;
        }).when(storage).upload(anyString(), anyString(), any(InputStream.class), anyLong(), anyString());

        var stored = uploader.upload(new ByteArrayInputStream(WAV), WAV.length, "audio/wav", ownerId);

        assertThat(stored.objectKey()).matches("tests/authoring/" + owner + "/[0-9a-f-]{36}\\.wav");
        assertThat(stored.url()).isEqualTo("http://localhost/audio.wav");
        verify(storage).upload(eq("learning"), eq(stored.objectKey()), any(InputStream.class), eq((long) WAV.length),
                eq("audio/wav"));
        verify(storage).presignGet("learning", stored.objectKey(), Duration.ofHours(1));
        // The header was read to check it, but the whole file still reaches storage.
        assertThat(sent.get()).isEqualTo(WAV);
        verify(ownerId, times(1)).get();
    }

    @Test
    void storesAnMp3WithTheMp3Extension() throws Exception {
        when(ownerId.get()).thenReturn(owner);
        signedUrl("http://localhost/audio.mp3");

        var stored = uploader.upload(new ByteArrayInputStream(MP3), MP3.length, "audio/mpeg", ownerId);

        assertThat(stored.objectKey()).matches("tests/authoring/" + owner + "/[0-9a-f-]{36}\\.mp3");
        verify(storage).upload(eq("learning"), eq(stored.objectKey()), any(InputStream.class), eq((long) MP3.length),
                eq("audio/mpeg"));
    }

    @Test
    void givesEveryFileItsOwnKey() throws Exception {
        when(ownerId.get()).thenReturn(owner);
        signedUrl("http://localhost/audio.wav");

        var first = uploader.upload(new ByteArrayInputStream(WAV), WAV.length, "audio/wav", ownerId);
        var second = uploader.upload(new ByteArrayInputStream(WAV), WAV.length, "audio/wav", ownerId);

        assertThat(first.objectKey()).isNotEqualTo(second.objectKey());
    }

    @Test
    void acceptsTheSmallestAndLargestSizeAllowed() throws Exception {
        when(ownerId.get()).thenReturn(owner);
        signedUrl("http://localhost/audio.wav");

        assertThatCode(() -> uploader.upload(new ByteArrayInputStream(WAV), 12, "audio/wav", ownerId))
                .doesNotThrowAnyException();
        assertThatCode(() -> uploader.upload(new ByteArrayInputStream(WAV), TWELVE_MIB, "audio/wav", ownerId))
                .doesNotThrowAnyException();
    }

    @Test
    void refusesAFileUnderTwelveBytesWithoutReadingIt() {
        InputStream input = mock(InputStream.class);

        assertInvalid(() -> uploader.upload(input, 11, "audio/wav", ownerId), "TEST_MEDIA_INVALID",
                "Choose a WAV or MP3 file of at most 12 MB");

        verifyNoInteractions(storage, input, ownerId);
    }

    @Test
    void refusesAFileOverTwelveMegabytesWithoutReadingIt() {
        InputStream input = mock(InputStream.class);

        assertInvalid(() -> uploader.upload(input, TWELVE_MIB + 1, "audio/wav", ownerId), "TEST_MEDIA_INVALID",
                "Choose a WAV or MP3 file of at most 12 MB");

        verifyNoInteractions(storage, input, ownerId);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "image/png", "audio/ogg", "audio/mp3", "audio/x-wav", "AUDIO/WAV", "" })
    void refusesAnyTypeButWavAndMpegWithoutReadingTheFile(String type) {
        InputStream input = mock(InputStream.class);

        assertInvalid(() -> uploader.upload(input, WAV.length, type, ownerId), "TEST_MEDIA_INVALID",
                "Choose a WAV or MP3 file of at most 12 MB");

        verifyNoInteractions(storage, input, ownerId);
    }

    @Test
    void refusesFileBytesThatAreNotTheDeclaredFormatBeforeAskingWhoSentIt() {
        assertInvalid(() -> uploader.upload(new ByteArrayInputStream(MP3), MP3.length, "audio/wav", ownerId),
                "TEST_MEDIA_INVALID", "The file does not match its audio format");

        verifyNoInteractions(storage, ownerId);
    }

    @Test
    void reportsAFileThatCannotBeReadAsUnreadable() {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("disk gone");
            }
        };

        assertInvalid(() -> uploader.upload(broken, WAV.length, "audio/wav", ownerId), "TEST_MEDIA_UNREADABLE",
                "The audio file could not be read");

        verify(storage, never()).upload(anyString(), anyString(), any(InputStream.class), anyLong(), anyString());
        verifyNoInteractions(ownerId);
    }

    @Test
    void usesTheErrorCodePrefixItWasBuiltWith() {
        var other = new AuthoringAudioUploader(storage, "learning", "other/authoring", "OTHER_MEDIA");

        assertThatThrownBy(() -> other.upload(new ByteArrayInputStream(WAV), 5, "audio/wav", ownerId))
                .isInstanceOfSatisfying(BadRequestException.class,
                        e -> assertThat(e.getCode()).isEqualTo("OTHER_MEDIA_INVALID"));
    }
}
