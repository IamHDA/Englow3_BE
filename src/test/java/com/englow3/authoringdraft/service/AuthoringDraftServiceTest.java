package com.englow3.authoringdraft.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;

import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.authoringdraft.dto.projection.AuthoringDraftSummaryRow;
import com.englow3.authoringdraft.dto.result.AuthoringDraftResult;
import com.englow3.authoringdraft.dto.result.AuthoringDraftSummaryResult;
import com.englow3.authoringdraft.dto.result.SavedAuthoringDraftResult;
import com.englow3.authoringdraft.entity.AuthoringDraft;
import com.englow3.authoringdraft.repository.AuthoringDraftRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.user.api.UserDirectory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AuthoringDraftServiceTest {

    private static final DraftContentType EXAM = DraftContentType.EXAM;

    private final AuthoringDraftRepository draftRepo = mock(AuthoringDraftRepository.class);
    private final UserDirectory userDirectory = mock(UserDirectory.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Instant now = Instant.parse("2026-12-09T10:00:00Z");
    private final AuthoringDraftService service = new AuthoringDraftService(draftRepo, userDirectory, mapper,
            Clock.fixed(now, ZoneOffset.UTC));

    private final UUID me = UUID.randomUUID();
    private final UUID content = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        when(userDirectory.requireCurrentUserId()).thenReturn(me);
        when(draftRepo.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    private JsonNode document(String json) {
        return mapper.readTree(json);
    }

    private AuthoringDraft existing(UUID author, String json) {
        AuthoringDraft draft = AuthoringDraft.start(EXAM, content, author, json, now.minusSeconds(60));
        when(draftRepo.findByAuthorUserIdAndContentTypeAndContentId(author, EXAM, content))
                .thenReturn(Optional.of(draft));
        return draft;
    }

    private static String errorCode(Throwable failure) {
        return failure instanceof ConflictException conflict ? conflict.getCode()
                : ((BadRequestException) failure).getCode();
    }

    @Nested
    class Reading {

        @Test
        void returnsTheCallersOwnDraftWithItsVersionAndDocument() {
            existing(me, "{\"title\":\"A\"}");

            Optional<AuthoringDraftResult> found = service.find(EXAM, content);

            assertThat(found).get().satisfies(result -> {
                assertThat(result.version()).isZero();
                assertThat(result.savedAt()).isEqualTo(now.minusSeconds(60));
                assertThat(result.document()).isEqualTo(document("{\"title\":\"A\"}"));
            });
        }

        @Test
        void isEmptyWhenTheCallerHasNoDraftOfThatContent() {
            assertThat(service.find(EXAM, content)).isEmpty();
        }

        @Test
        void listsTheCallersDraftsWithoutTheirDocuments() {
            when(draftRepo.findByAuthorUserIdOrderBySavedAtDesc(me))
                    .thenReturn(List.of(new AuthoringDraftSummaryRow(EXAM, content, now),
                            new AuthoringDraftSummaryRow(DraftContentType.FLASHCARD_SET, null, now.minusSeconds(5))));

            assertThat(service.listMine()).containsExactly(new AuthoringDraftSummaryResult(EXAM, content, now),
                    new AuthoringDraftSummaryResult(DraftContentType.FLASHCARD_SET, null, now.minusSeconds(5)));
        }
    }

    @Nested
    class Saving {

        @Test
        void startsADraftAtVersionZeroWhenTheCallerHasNone() {
            SavedAuthoringDraftResult saved = service.save(EXAM, content, null, document("{\"title\":\"A\"}"));

            ArgumentCaptor<AuthoringDraft> written = ArgumentCaptor.forClass(AuthoringDraft.class);
            verify(draftRepo).saveAndFlush(written.capture());
            assertThat(written.getValue().getAuthorUserId()).isEqualTo(me);
            assertThat(written.getValue().getContentType()).isEqualTo(EXAM);
            assertThat(written.getValue().getContentId()).isEqualTo(content);
            assertThat(written.getValue().getDocument()).isEqualTo("{\"title\":\"A\"}");
            assertThat(saved).isEqualTo(new SavedAuthoringDraftResult(0, now));
        }

        @Test
        void startsTheDraftOfContentNotCreatedYetWithANullContentId() {
            service.save(EXAM, null, null, document("{}"));

            ArgumentCaptor<AuthoringDraft> written = ArgumentCaptor.forClass(AuthoringDraft.class);
            verify(draftRepo).saveAndFlush(written.capture());
            assertThat(written.getValue().getContentId()).isNull();
        }

        @Test
        void overwritesTheDraftWhenTheCallerSendsItsVersion() {
            AuthoringDraft draft = existing(me, "{\"title\":\"A\"}");

            service.save(EXAM, content, 0L, document("{\"title\":\"B\"}"));

            assertThat(draft.getDocument()).isEqualTo("{\"title\":\"B\"}");
            assertThat(draft.getSavedAt()).isEqualTo(now);
            verify(draftRepo).saveAndFlush(draft);
        }

        @Test
        void refusesAVersionThatIsNotTheDraftsAndWritesNothing() {
            AuthoringDraft draft = existing(me, "{\"title\":\"A\"}");

            assertThatThrownBy(() -> service.save(EXAM, content, 4L, document("{}")))
                    .isInstanceOf(ConflictException.class)
                    .satisfies(failure -> assertThat(errorCode(failure)).isEqualTo("CONTENT_CHANGED"));
            assertThat(draft.getDocument()).isEqualTo("{\"title\":\"A\"}");
            verify(draftRepo, never()).saveAndFlush(any());
        }

        @Test
        void refusesNoVersionWhenAnotherTabAlreadyStartedTheDraft() {
            existing(me, "{}");

            assertThatThrownBy(() -> service.save(EXAM, content, null, document("{}")))
                    .isInstanceOf(ConflictException.class)
                    .satisfies(failure -> assertThat(errorCode(failure)).isEqualTo("CONTENT_CHANGED"));
            verify(draftRepo, never()).saveAndFlush(any());
        }

        @Test
        void refusesAVersionWhenTheDraftIsGone() {
            assertThatThrownBy(() -> service.save(EXAM, content, 2L, document("{}")))
                    .isInstanceOf(ConflictException.class)
                    .satisfies(failure -> assertThat(errorCode(failure)).isEqualTo("CONTENT_CHANGED"));
            verify(draftRepo, never()).saveAndFlush(any());
        }

        @Test
        void anotherAuthorsDraftOfTheSameContentIsNotTheCallers() {
            existing(UUID.randomUUID(), "{\"title\":\"theirs\"}");

            service.save(EXAM, content, null, document("{\"title\":\"mine\"}"));

            ArgumentCaptor<AuthoringDraft> written = ArgumentCaptor.forClass(AuthoringDraft.class);
            verify(draftRepo).saveAndFlush(written.capture());
            assertThat(written.getValue().getAuthorUserId()).isEqualTo(me);
        }

        @Test
        void turnsTwoTabsStartingTheSameDraftAtOnceIntoContentChanged() {
            when(draftRepo.saveAndFlush(any()))
                    .thenThrow(new DataIntegrityViolationException("uq_authoring_draft_content"));

            assertThatThrownBy(() -> service.save(EXAM, content, null, document("{}")))
                    .isInstanceOf(ConflictException.class)
                    .satisfies(failure -> assertThat(errorCode(failure)).isEqualTo("CONTENT_CHANGED"));
        }

        @Test
        void refusesADocumentThatIsNotAJsonObject() {
            for (String json : new String[] { "[1]", "\"text\"", "7", "null" }) {
                assertThatThrownBy(() -> service.save(EXAM, content, null, document(json)))
                        .isInstanceOf(BadRequestException.class)
                        .satisfies(failure -> assertThat(errorCode(failure)).isEqualTo("AUTHORING_DRAFT_INVALID"));
            }
            verify(draftRepo, never()).saveAndFlush(any());
        }

        @Test
        void refusesADocumentOverTheSizeLimit() {
            String big = "x".repeat(AuthoringDraftService.MAX_DOCUMENT_BYTES);

            assertThatThrownBy(() -> service.save(EXAM, content, null, document("{\"text\":\"" + big + "\"}")))
                    .isInstanceOf(BadRequestException.class)
                    .satisfies(failure -> assertThat(errorCode(failure)).isEqualTo("AUTHORING_DRAFT_TOO_LARGE"));
            verify(draftRepo, never()).saveAndFlush(any());
        }

        @Test
        void countsTheLimitInBytesNotCharacters() {
            // 3 bytes each in UTF-8, so well under the limit in characters and over it in bytes.
            String vietnamese = "ạ".repeat(AuthoringDraftService.MAX_DOCUMENT_BYTES / 3);

            assertThatThrownBy(() -> service.save(EXAM, content, null, document("{\"text\":\"" + vietnamese + "\"}")))
                    .isInstanceOf(BadRequestException.class);
        }

        @Test
        void refusesANewDraftWhenTheCallerAlreadyHasTheMaximum() {
            when(draftRepo.countByAuthorUserId(me)).thenReturn((long) AuthoringDraftService.MAX_DRAFTS_PER_AUTHOR);

            assertThatThrownBy(() -> service.save(EXAM, content, null, document("{}")))
                    .isInstanceOf(ConflictException.class)
                    .satisfies(failure -> assertThat(errorCode(failure)).isEqualTo("AUTHORING_DRAFT_LIMIT"));
            verify(draftRepo, never()).saveAndFlush(any());
        }

        @Test
        void stillOverwritesADraftWhenTheCallerIsAtTheMaximum() {
            when(draftRepo.countByAuthorUserId(me)).thenReturn((long) AuthoringDraftService.MAX_DRAFTS_PER_AUTHOR);
            AuthoringDraft draft = existing(me, "{}");

            service.save(EXAM, content, 0L, document("{\"title\":\"B\"}"));

            verify(draftRepo).saveAndFlush(draft);
        }
    }

    @Nested
    class Discarding {

        @Test
        void deleteDropsOnlyTheCallersDraft() {
            service.delete(EXAM, content);

            verify(draftRepo).deleteOwn(me, EXAM, content);
        }

        @Test
        void discardDropsTheNamedUsersDraftOfThatContent() {
            UUID author = UUID.randomUUID();

            service.discard(EXAM, content, author);

            verify(draftRepo).deleteOwn(author, EXAM, content);
            verify(draftRepo, never()).deleteAllOf(any(), any());
        }

        @Test
        void aNullContentIdDiscardsTheUsersNotYetCreatedContent() {
            service.discard(EXAM, null, me);

            verify(draftRepo).deleteOwn(me, EXAM, null);
        }

        @Test
        void discardAllDropsEveryAuthorsDraftOfTheContent() {
            service.discardAll(EXAM, content);

            verify(draftRepo).deleteAllOf(EXAM, content);
            verify(draftRepo, never()).deleteOwn(any(), any(), any());
        }
    }

    @Test
    void removesDraftsNobodyWroteForThirtyDays() {
        when(draftRepo.deleteSavedBefore(any())).thenReturn(2);

        assertThat(service.removeStale()).isEqualTo(2);

        verify(draftRepo).deleteSavedBefore(eq(Instant.parse("2026-11-09T10:00:00Z")));
    }
}
