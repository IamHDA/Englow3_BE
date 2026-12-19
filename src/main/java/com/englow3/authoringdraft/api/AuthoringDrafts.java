package com.englow3.authoringdraft.api;

import java.util.UUID;

/**
 * What the content modules ask of the autosave drafts. Both calls join the caller's transaction, so a draft goes away
 * only if the save that made it obsolete commits.
 */
public interface AuthoringDrafts {

    /** Drops the author's own draft of one content; a null {@code contentIdOrNull} is their not-yet-created content. */
    void discard(DraftContentType type, UUID contentIdOrNull, UUID userId);

    /** Drops every author's draft of one content, once it can no longer be edited. */
    void discardAll(DraftContentType type, UUID contentId);
}
