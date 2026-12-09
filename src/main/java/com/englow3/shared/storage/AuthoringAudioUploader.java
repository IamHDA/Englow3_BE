package com.englow3.shared.storage;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

import com.englow3.shared.error.BadRequestException;

public class AuthoringAudioUploader {

    private static final String WAV = "audio/wav";
    private static final String MP3 = "audio/mpeg";

    private static final int HEADER_LENGTH = 12;
    private static final long MAX_BYTES = 12L * 1024 * 1024;
    private static final Duration URL_TTL = Duration.ofHours(1);

    private final ObjectStorageClient storage;
    private final String bucket;
    private final String keyPrefix;
    private final String errorCodePrefix;

    public AuthoringAudioUploader(ObjectStorageClient storage, String bucket, String keyPrefix,
            String errorCodePrefix) {
        this.storage = storage;
        this.bucket = bucket;
        this.keyPrefix = keyPrefix;
        this.errorCodePrefix = errorCodePrefix;
    }

    public UploadedAudio upload(InputStream content, long length, String type, Supplier<UUID> ownerId) {
        // ------------- [1]. A WAV or MP3 of an accepted size -------------
        if (length < HEADER_LENGTH || length > MAX_BYTES || !(WAV.equals(type) || MP3.equals(type))) {
            throw new BadRequestException(errorCodePrefix + "_INVALID", "Choose a WAV or MP3 file of at most 12 MB");
        }
        try {
            // ------------- [2]. The first bytes must match the declared format -------------
            var buffered = new BufferedInputStream(content);
            buffered.mark(HEADER_LENGTH);
            byte[] header = buffered.readNBytes(HEADER_LENGTH);
            buffered.reset();
            if (!AudioFileHeader.matches(header, type)) {
                throw new BadRequestException(errorCodePrefix + "_INVALID", "The file does not match its audio format");
            }
            // ------------- [3]. Store it under the owner's folder and return a signed link -------------
            String key = keyPrefix + "/" + ownerId.get() + "/" + UUID.randomUUID()
                    + (WAV.equals(type) ? ".wav" : ".mp3");
            storage.upload(bucket, key, buffered, length, type);
            return new UploadedAudio(key, storage.presignGet(bucket, key, URL_TTL).toString());
        } catch (IOException e) {
            throw new BadRequestException(errorCodePrefix + "_UNREADABLE", "The audio file could not be read");
        }
    }

    public record UploadedAudio(String objectKey, String url) {
    }
}
