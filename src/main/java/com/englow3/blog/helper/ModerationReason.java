package com.englow3.blog.helper;

import com.englow3.shared.error.BadRequestException;

public final class ModerationReason {

    public static final int MAX_LENGTH = 500;

    private ModerationReason() {
    }

    public static String valid(String reason) {
        String stripped = reason == null ? "" : reason.strip();
        if (stripped.isEmpty() || stripped.length() > MAX_LENGTH) {
            throw new BadRequestException("BLOG_MODERATION_REASON_INVALID",
                    "A reason needs 1 to %d characters".formatted(MAX_LENGTH));
        }
        return stripped;
    }
}
