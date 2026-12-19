package com.englow3.exam.service;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.storage.AudioFileHeader;
import com.englow3.shared.storage.ImageFileHeader;
import com.englow3.shared.storage.ObjectStorageClient;
import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
public class ExamMediaUploadService {
    private static final Map<String, String> TYPES = Map.of("audio/mpeg", "mp3", "audio/wav", "wav", "image/jpeg",
            "jpg", "image/png", "png");
    private final AdminExamService exams;
    private final ObjectStorageClient storage;
    private final String bucket;

    public ExamMediaUploadService(AdminExamService exams, ObjectStorageClient storage,
            @Value("${app.storage.exam-bucket}") String bucket) {
        this.exams = exams;
        this.storage = storage;
        this.bucket = bucket;
    }

    private String extension(String type, long size) {
        String ext = type == null ? null : TYPES.get(type);
        if (ext == null)
            throw new BadRequestException("MEDIA_TYPE_NOT_SUPPORTED", "Use MP3, WAV, JPEG or PNG");
        long limit = type.startsWith("audio/") ? 50L * 1024 * 1024 : 10L * 1024 * 1024;
        if (size < 12 || size > limit)
            throw new BadRequestException("MEDIA_SIZE_INVALID", "Audio limit is 50 MiB; image limit is 10 MiB");
        return ext;
    }

    public Ticket ticket(UUID examId, String type, long size) {
        exams.requireMediaAccess(examId);
        String ext = extension(type, size);
        String key = examId + "/incoming/" + UUID.randomUUID() + "." + ext;
        return new Ticket(key, storage.presignPut(bucket, key, type, size, Duration.ofMinutes(15)).toString());
    }

    public Media complete(UUID examId, String source) {
        // ------------- [1]. Only a key this draft was issued, named as the ticket promised -------------
        exams.requireMediaAccess(examId);
        String prefix = examId + "/incoming/";
        if (source == null || !source.startsWith(prefix) || !source.substring(prefix.length())
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(mp3|wav|jpg|png)"))
            throw new BadRequestException("MEDIA_KEY_NOT_IN_EXAM", "Choose an upload issued for this draft");
        // ------------- [2]. The stored type must match the key's extension -------------
        var before = storage.metadata(bucket, source);
        String ext = extension(before.contentType(), before.contentLength());
        if (!source.endsWith("." + ext))
            throw new BadRequestException("MEDIA_CONTENT_MISMATCH", "The upload format does not match its ticket");
        // ------------- [3]. Copy it out of the incoming folder -------------
        boolean audio = before.contentType().startsWith("audio/");
        String target = examId + (audio ? "/audios/" : "/images/") + UUID.randomUUID() + "." + ext;
        storage.copy(bucket, source, target);
        // ------------- [4]. The copy is unchanged and its bytes match the type; else remove it -------------
        try {
            var stored = storage.metadata(bucket, target);
            extension(stored.contentType(), stored.contentLength());
            if (!before.equals(stored))
                throw new BadRequestException("MEDIA_CONTENT_MISMATCH", "Upload changed while being finalized");
            byte[] header = storage.header(bucket, target, ImageFileHeader.LENGTH);
            if (audio ? !AudioFileHeader.matches(header, stored.contentType())
                    : !ImageFileHeader.matches(header, stored.contentType()))
                throw new BadRequestException("MEDIA_CONTENT_MISMATCH", "File bytes do not match the declared format");
            exams.requireMediaAccess(examId);
            return new Media(target, storage.presignGet(bucket, target, Duration.ofHours(1)).toString());
        } catch (RuntimeException error) {
            try {
                storage.delete(bucket, target);
            } catch (RuntimeException cleanup) {
                log.warn("Unattached exam media cleanup failed");
            }
            throw error;
        } finally {
            // ------------- [5]. The incoming upload is removed either way -------------
            try {
                storage.delete(bucket, source);
            } catch (RuntimeException cleanup) {
                log.warn("Temporary exam upload cleanup failed");
            }
        }
    }

    public record Ticket(String objectKey, String uploadUrl) {
    }

    public record Media(String objectKey, String mediaUrl) {
    }
}
