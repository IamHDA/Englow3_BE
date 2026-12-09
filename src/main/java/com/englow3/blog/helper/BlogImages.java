package com.englow3.blog.helper;

import java.util.UUID;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.storage.ImageFileHeader;

public final class BlogImages {

    private BlogImages() {
    }

    public static void requireAccepted(String contentType, long contentLength) {
        if (ImageFileHeader.uploadExtension(contentType) == null) {
            throw new BadRequestException("BLOG_IMAGE_TYPE_NOT_ALLOWED",
                    "Images must be JPEG, PNG or WebP; %s is not accepted".formatted(contentType));
        }
        if (contentLength <= 0 || contentLength > ImageFileHeader.MAX_UPLOAD_BYTES) {
            throw new BadRequestException("BLOG_IMAGE_TOO_LARGE", "An image must be between 1 byte and %d MB"
                    .formatted(ImageFileHeader.MAX_UPLOAD_BYTES / (1024 * 1024)));
        }
    }

    public static String objectKey(UUID uploaderId, UUID imageId, String contentType) {
        return "posts/%s/%s.%s".formatted(uploaderId, imageId, extensionFor(contentType));
    }

    private static String extensionFor(String contentType) {
        String extension = ImageFileHeader.uploadExtension(contentType);
        if (extension == null) {
            throw new IllegalArgumentException("Not an accepted blog image type: " + contentType);
        }
        return extension;
    }
}
