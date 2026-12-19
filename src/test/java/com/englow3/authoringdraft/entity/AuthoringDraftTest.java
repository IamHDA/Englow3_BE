package com.englow3.authoringdraft.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;

class AuthoringDraftTest {

    private static final Instant STARTED = Instant.parse("2026-12-09T08:00:00Z");
    private static final Instant LATER = Instant.parse("2026-12-09T08:05:00Z");

    private final UUID author = UUID.randomUUID();
    private final UUID content = UUID.randomUUID();

    private AuthoringDraft draft() {
        return AuthoringDraft.start(DraftContentType.EXAM, content, author, "{\"title\":\"A\"}", STARTED);
    }

    @Test
    void aStartedDraftKeepsWhatItWasGiven() {
        AuthoringDraft draft = draft();

        assertThat(draft.getId()).isNotNull();
        assertThat(draft.getContentType()).isEqualTo(DraftContentType.EXAM);
        assertThat(draft.getContentId()).isEqualTo(content);
        assertThat(draft.getAuthorUserId()).isEqualTo(author);
        assertThat(draft.getDocument()).isEqualTo("{\"title\":\"A\"}");
        assertThat(draft.getVersion()).isZero();
        assertThat(draft.getSavedAt()).isEqualTo(STARTED);
    }

    @Test
    void contentNotCreatedYetHasNoContentId() {
        AuthoringDraft draft = AuthoringDraft.start(DraftContentType.FLASHCARD_SET, null, author, "{}", STARTED);

        assertThat(draft.getContentId()).isNull();
    }

    @Test
    void replacingAtTheCurrentVersionWritesTheDocument() {
        AuthoringDraft draft = draft();

        draft.replace(0, "{\"title\":\"B\"}", LATER);

        assertThat(draft.getDocument()).isEqualTo("{\"title\":\"B\"}");
        assertThat(draft.getSavedAt()).isEqualTo(LATER);
    }

    @Test
    void replacingAtAnotherVersionIsRefusedAndChangesNothing() {
        AuthoringDraft draft = draft();

        assertThatThrownBy(() -> draft.replace(3, "{\"title\":\"B\"}", LATER)).isInstanceOf(ConflictException.class)
                .extracting(failure -> ((ConflictException) failure).getCode()).isEqualTo("CONTENT_CHANGED");
        assertThat(draft.getDocument()).isEqualTo("{\"title\":\"A\"}");
        assertThat(draft.getSavedAt()).isEqualTo(STARTED);
    }

    @Test
    void onlyTheAuthorOwnsTheDraft() {
        AuthoringDraft draft = draft();

        assertThatCode(() -> draft.requireOwnedBy(author)).doesNotThrowAnyException();
        assertThatThrownBy(() -> draft.requireOwnedBy(UUID.randomUUID())).isInstanceOf(ForbiddenException.class);
    }
}
