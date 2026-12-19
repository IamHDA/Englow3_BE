package com.englow3.dictation.service;

import java.io.InputStream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.englow3.dictation.dto.result.DictationMediaResult;
import com.englow3.shared.storage.AuthoringAudioUploader;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.user.api.UserDirectory;

@Service
public class DictationMediaService {
    private final UserDirectory users;
    private final AuthoringAudioUploader uploader;

    public DictationMediaService(ObjectStorageClient storage, UserDirectory users,
            @Value("${app.storage.learning-bucket}") String bucket) {
        this.users = users;
        this.uploader = new AuthoringAudioUploader(storage, bucket, "dictation/authoring", "DICTATION_MEDIA");
    }

    public DictationMediaResult upload(InputStream content, long length, String type) {
        var stored = uploader.upload(content, length, type, users::requireCurrentUserId);
        return new DictationMediaResult(stored.objectKey(), stored.url());
    }
}
