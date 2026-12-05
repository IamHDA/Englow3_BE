package com.englow3.blog.helper;

import com.englow3.shared.error.BadRequestException;

/**
 * The reason a moderator gives for hiding, restoring, removing or dismissing. It is kept where it matters afterwards -
 * as the resolution note of the reports the action closes, and as the note a hidden or removed post shows its author -
 * so both places take it through this one rule.
 */
public final class ModerationReason {

    /** The width of {@code blog_reports.resolution_note} and {@code blog_posts.moderation_note}. */
    public static final int MAX_LENGTH = 500;

    private ModerationReason() {
    }

    /** The reason as it will be kept: stripped, 1 to {@value #MAX_LENGTH} characters. */
    public static String valid(String reason) {
        String stripped = reason == null ? "" : reason.strip();
        if (stripped.isEmpty() || stripped.length() > MAX_LENGTH) {
            throw new BadRequestException("BLOG_MODERATION_REASON_INVALID",
                    "A reason needs 1 to %d characters".formatted(MAX_LENGTH));
        }
        return stripped;
    }
}
