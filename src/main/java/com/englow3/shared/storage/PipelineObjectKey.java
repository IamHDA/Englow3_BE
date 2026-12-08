package com.englow3.shared.storage;

import java.net.URI;
import java.net.URISyntaxException;

public final class PipelineObjectKey {

    private PipelineObjectKey() {
    }

    public static String objectKey(String urlOrKey) {
        if (urlOrKey == null || urlOrKey.isBlank()) {
            return null;
        }
        String value = urlOrKey.strip();
        if (!value.startsWith("http://") && !value.startsWith("https://")) {
            return value.startsWith("/") ? value.substring(1) : value;
        }
        try {
            String path = new URI(value).getPath();
            return path == null || path.isBlank() || path.equals("/") ? null : path.substring(1);
        } catch (URISyntaxException unreadable) {
            return value;
        }
    }
}
