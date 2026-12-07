package com.englow3.shared.storage;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

import com.englow3.shared.error.BadRequestException;

/**
 * Checks a WAV or MP3 file sent through an authoring screen and stores it in a bucket, in a folder of its own owner.
 * <p>
 * The checks run before anything is read from the file or written to storage: the declared type and size, then the
 * file's own first bytes, since the declared type is only the client's word. The object key is
 * {@code <keyPrefix>/<owner>/<random id>.<wav|mp3>}.
 * <p>
 * What differs between callers is passed in, not decided here: the bucket, the key prefix (which module's files these
 * are) and the prefix of the error codes, so each caller keeps its own codes and its own place in the bucket.
 */
public class AuthoringAudioUploader {

    private static final String WAV = "audio/wav";
    private static final String MP3 = "audio/mpeg";

    /** Enough of the file for {@link AudioFileHeader} to tell the formats apart; also the smallest file accepted. */
    private static final int HEADER_LENGTH = 12;
    private static final long MAX_BYTES = 12L * 1024 * 1024;
    private static final Duration URL_TTL = Duration.ofHours(1);

    private final ObjectStorageClient storage;
    private final String bucket;
    private final String keyPrefix;
    private final String errorCodePrefix;

    /**
     * @param keyPrefix
     *            folder the files go under, without a trailing slash, for example {@code flashcards/authoring}
     * @param errorCodePrefix
     *            start of the error codes; {@code _INVALID} and {@code _UNREADABLE} are appended
     */
    public AuthoringAudioUploader(ObjectStorageClient storage, String bucket, String keyPrefix,
            String errorCodePrefix) {
        this.storage = storage;
        this.bucket = bucket;
        this.keyPrefix = keyPrefix;
        this.errorCodePrefix = errorCodePrefix;
    }

    /**
     * Stores the file and signs a link to read it for an hour.
     *
     * @param ownerId
     *            asked for only once the file has passed every check, so a refused file never needs to know who sent it
     */
    public UploadedAudio upload(InputStream content, long length, String type, Supplier<UUID> ownerId) {
        if (length < HEADER_LENGTH || length > MAX_BYTES || !(WAV.equals(type) || MP3.equals(type))) {
            throw new BadRequestException(errorCodePrefix + "_INVALID", "Choose a WAV or MP3 file of at most 12 MB");
        }
        try {
            var buffered = new BufferedInputStream(content);
            buffered.mark(HEADER_LENGTH);
            byte[] header = buffered.readNBytes(HEADER_LENGTH);
            buffered.reset();
            if (!AudioFileHeader.matches(header, type)) {
                throw new BadRequestException(errorCodePrefix + "_INVALID", "The file does not match its audio format");
            }
            String key = keyPrefix + "/" + ownerId.get() + "/" + UUID.randomUUID()
                    + (WAV.equals(type) ? ".wav" : ".mp3");
            storage.upload(bucket, key, buffered, length, type);
            return new UploadedAudio(key, storage.presignGet(bucket, key, URL_TTL).toString());
        } catch (IOException e) {
            throw new BadRequestException(errorCodePrefix + "_UNREADABLE", "The audio file could not be read");
        }
    }

    /** Where the file was stored and a temporary link to read it. */
    public record UploadedAudio(String objectKey, String url) {
    }
}
