package com.englow3.flashcard.service;

import java.io.InputStream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.englow3.flashcard.dto.result.FlashcardMediaResult;
import com.englow3.shared.storage.AuthoringAudioUploader;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.user.api.UserDirectory;

@Service
public class FlashcardMediaService {
    private final UserDirectory users;
    private final AuthoringAudioUploader uploader;

    public FlashcardMediaService(ObjectStorageClient storage, UserDirectory users,
            @Value("${app.storage.learning-bucket}") String bucket) {
        this.users = users;
        this.uploader = new AuthoringAudioUploader(storage, bucket, "flashcards/authoring", "FLASHCARD_MEDIA");
    }

    public FlashcardMediaResult upload(InputStream content, long length, String type) {
        var stored = uploader.upload(content, length, type, users::requireCurrentUserId);
        return new FlashcardMediaResult(stored.objectKey(), stored.url());
    }
}
