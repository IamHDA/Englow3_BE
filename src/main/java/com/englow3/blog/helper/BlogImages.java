package com.englow3.blog.helper;

import java.util.Set;
import java.util.UUID;

import com.englow3.shared.error.BadRequestException;

public final class BlogImages {

    public static final long MAX_BYTES = 5L * 1024 * 1024;

    public static final Set<String> TYPES = Set.of("image/jpeg", "image/png", "image/webp");

    private BlogImages() {
    }

    public static void requireAccepted(String contentType, long contentLength) {
        if (contentType == null || !TYPES.contains(contentType)) {
            throw new BadRequestException("BLOG_IMAGE_TYPE_NOT_ALLOWED",
                    "Images must be JPEG, PNG or WebP; %s is not accepted".formatted(contentType));
        }
        if (contentLength <= 0 || contentLength > MAX_BYTES) {
            throw new BadRequestException("BLOG_IMAGE_TOO_LARGE",
                    "An image must be between 1 byte and %d MB".formatted(MAX_BYTES / (1024 * 1024)));
        }
    }

    public static String objectKey(UUID uploaderId, UUID imageId, String contentType) {
        return "posts/%s/%s.%s".formatted(uploaderId, imageId, extensionFor(contentType));
    }

    private static String extensionFor(String contentType) {
        return switch (contentType) {
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            case "image/webp" -> "webp";
            default -> throw new IllegalArgumentException("Not an accepted blog image type: " + contentType);
        };
    }
}
