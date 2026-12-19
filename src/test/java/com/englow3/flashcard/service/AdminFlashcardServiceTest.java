package com.englow3.flashcard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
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
import org.mockito.InOrder;

import com.englow3.authoringdraft.api.AuthoringDrafts;
import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.flashcard.dto.command.AddFlashcardsCommand.NewCard;
import com.englow3.flashcard.dto.command.AddFlashcardsCommand;
import com.englow3.flashcard.dto.command.CreateFlashcardSetCommand;
import com.englow3.flashcard.dto.command.SaveAuthoringCommand;
import com.englow3.flashcard.entity.Flashcard;
import com.englow3.flashcard.entity.FlashcardSet;
import com.englow3.flashcard.entity.FlashcardSetStatus;
import com.englow3.flashcard.repository.FlashcardRepository;
import com.englow3.flashcard.repository.FlashcardSetRepository;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.UserDirectory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Orchestration only. The publish and archive rules live in FlashcardSet and are covered there; this asserts which
 * repository call the service makes and with what.
 */
class AdminFlashcardServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-26T10:00:00Z"), ZoneOffset.UTC);
    private static final CreateFlashcardSetCommand METADATA = new CreateFlashcardSetCommand("toeic-unit-1",
            "TOEIC Unit 1", "", "TOEIC", "B1");

    private final FlashcardSetRepository setRepo = mock(FlashcardSetRepository.class);
    private final FlashcardRepository cardRepo = mock(FlashcardRepository.class);
    private final UserDirectory userDirectory = mock(UserDirectory.class);
    private final CurrentUser currentUser = mock(CurrentUser.class);

    private final AuthoringDrafts authoringDrafts = mock(AuthoringDrafts.class);

    private final AdminFlashcardService service = new AdminFlashcardService(setRepo, cardRepo, userDirectory,
            authoringDrafts, currentUser, JsonMapper.builderWithJackson2Defaults().build(), CLOCK,
            mock(PresignedUrlResolver.class));

    private final UUID authorId = UUID.randomUUID();
    private FlashcardSet set;

    @BeforeEach
    void setUp() {
        set = FlashcardSet.draft("toeic-unit-1", "TOEIC Unit 1", "", "TOEIC", "B1", authorId, Instant.now());
        when(userDirectory.requireCurrentUserId()).thenReturn(authorId);
        when(setRepo.findByIdForUpdate(set.getId())).thenReturn(Optional.of(set));
        when(setRepo.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(cardRepo.countByFlashcardSetId(set.getId())).thenReturn(0L);
    }

    private NewCard card(String lemma) {
        return new NewCard(lemma, "noun", lemma + " (sense 1)", "/test/", null, null, null, "A definition",
                "Mot dinh nghia", "An example.", null, null, "B1");
    }

    @Nested
    class CreatingASet {

        @Test
        void refusesASlugThatIsAlreadyTaken() {
            when(setRepo.existsBySlug("toeic-unit-1")).thenReturn(true);

            assertThatThrownBy(() -> service
                    .createSet(new CreateFlashcardSetCommand("toeic-unit-1", "Another", "", "TOEIC", "B1")))
                            .isInstanceOf(ConflictException.class)
                            .hasFieldOrPropertyWithValue("code", "FLASHCARD_SET_SLUG_TAKEN");
        }
    }

    @Nested
    class AddingCards {

        @Test
        void numbersANewSetFromOne() {
            when(cardRepo.findMaxOrderNo(set.getId())).thenReturn(Optional.empty());

            service.addCards(new AddFlashcardsCommand(set.getId(), List.of(card("alpha"), card("beta"))));

            assertThat(savedCards()).extracting(Flashcard::getOrderNo).containsExactly(1, 2);
        }

        /** A second batch continues where the first stopped; restarting at one would collide on (set, order_no). */
        @Test
        void continuesNumberingFromTheCardsAlreadyThere() {
            when(cardRepo.findMaxOrderNo(set.getId())).thenReturn(Optional.of(7));

            service.addCards(new AddFlashcardsCommand(set.getId(), List.of(card("gamma"))));

            assertThat(savedCards()).extracting(Flashcard::getOrderNo).containsExactly(8);
        }

        /** Appending is additive - a new card is simply unseen by every learner, so a live set can still grow. */
        @Test
        void letsAnAdministratorAppendToAPublishedSet() {
            set.publish(1L, Instant.now());
            when(currentUser.hasRole("ADMIN")).thenReturn(true);
            when(cardRepo.findMaxOrderNo(set.getId())).thenReturn(Optional.of(1));

            service.addCards(new AddFlashcardsCommand(set.getId(), List.of(card("delta"))));

            assertThat(set.getStatus()).isEqualTo(FlashcardSetStatus.PUBLISHED);
            assertThat(savedCards()).hasSize(1);
        }

        /** Staff adding to a live set would put cards in front of learners that no reviewer has seen. */
        @Test
        void refusesStaffAppendingToAPublishedSet() {
            set.publish(1L, Instant.now());
            when(currentUser.hasRole("ADMIN")).thenReturn(false);

            assertThatThrownBy(() -> service.addCards(new AddFlashcardsCommand(set.getId(), List.of(card("delta")))))
                    .isInstanceOf(ForbiddenException.class).extracting(e -> ((ForbiddenException) e).getCode())
                    .isEqualTo("ACCESS_DENIED");
            verify(cardRepo, never()).saveAll(any());
        }

        /** What is approved has to be what was reviewed, so a set under review is frozen - for everyone. */
        @Test
        void refusesAppendingToASetUnderReview() {
            set.submitForReview(1L, Instant.now());
            when(currentUser.hasRole("ADMIN")).thenReturn(true);

            assertThatThrownBy(() -> service.addCards(new AddFlashcardsCommand(set.getId(), List.of(card("delta")))))
                    .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                    .isEqualTo("FLASHCARD_SET_NOT_EDITABLE");
            verify(cardRepo, never()).saveAll(any());
        }

        @Test
        void refusesAppendingToAnArchivedSet() {
            set.archive();
            when(currentUser.hasRole("ADMIN")).thenReturn(true);

            assertThatThrownBy(() -> service.addCards(new AddFlashcardsCommand(set.getId(), List.of(card("delta")))))
                    .isInstanceOf(ConflictException.class);
        }

        @SuppressWarnings("unchecked")
        private List<Flashcard> savedCards() {
            ArgumentCaptor<List<Flashcard>> captor = ArgumentCaptor.forClass(List.class);
            verify(cardRepo).saveAll(captor.capture());
            return captor.getValue();
        }
    }

    @Nested
    class Publishing {

        @Test
        void refusesASetWithNoCards() {
            when(cardRepo.countByFlashcardSetId(set.getId())).thenReturn(0L);

            assertThatThrownBy(() -> service.publish(set.getId())).isInstanceOf(ConflictException.class)
                    .hasFieldOrPropertyWithValue("code", "FLASHCARD_SET_EMPTY");
        }

        @Test
        void publishesASetThatHasCards() {
            when(cardRepo.countByFlashcardSetId(set.getId())).thenReturn(12L);

            service.publish(set.getId());

            assertThat(set.getStatus()).isEqualTo(FlashcardSetStatus.PUBLISHED);
            assertThat(set.getPublishedAt()).isNotNull();
        }

        /** The row is locked before the cards are counted, so a concurrent save cannot change them in between. */
        @Test
        void locksTheSetBeforeCountingItsCards() {
            when(cardRepo.countByFlashcardSetId(set.getId())).thenReturn(12L);

            service.publish(set.getId());

            InOrder order = inOrder(setRepo, cardRepo);
            order.verify(setRepo).findByIdForUpdate(set.getId());
            order.verify(cardRepo, atLeastOnce()).countByFlashcardSetId(set.getId());
        }
    }

    @Nested
    class DroppingAutosaveDrafts {

        /**
         * Once the set is frozen for review nobody can save into it, so no author's autosave of it is worth keeping.
         */
        @Test
        void dropsEveryAuthorsDraftOnceTheSetIsSentForReview() {
            when(cardRepo.countByFlashcardSetId(set.getId())).thenReturn(12L);

            service.submitForReview(set.getId());

            verify(authoringDrafts).discardAll(DraftContentType.FLASHCARD_SET, set.getId());
        }

        @Test
        void dropsEveryAuthorsDraftOnceTheSetIsPublishedStraightFromDraft() {
            when(cardRepo.countByFlashcardSetId(set.getId())).thenReturn(12L);

            service.publish(set.getId());

            verify(authoringDrafts).discardAll(DraftContentType.FLASHCARD_SET, set.getId());
        }

        @Test
        void dropsEveryAuthorsDraftOnceTheSetIsArchived() {
            service.archive(set.getId());

            verify(authoringDrafts).discardAll(DraftContentType.FLASHCARD_SET, set.getId());
        }

        @Test
        void keepsTheDraftsWhenTheSetCannotBeSentForReview() {
            when(cardRepo.countByFlashcardSetId(set.getId())).thenReturn(0L);

            assertThatThrownBy(() -> service.submitForReview(set.getId())).isInstanceOf(ConflictException.class)
                    .hasFieldOrPropertyWithValue("code", "FLASHCARD_SET_EMPTY");

            verifyNoInteractions(authoringDrafts);
        }

        @Test
        void keepsTheDraftsWhenTheSetIsAlreadyArchived() {
            set.archive();

            assertThatThrownBy(() -> service.archive(set.getId())).isInstanceOf(ConflictException.class)
                    .hasFieldOrPropertyWithValue("code", "ALREADY_ARCHIVED");

            verifyNoInteractions(authoringDrafts);
        }
    }

    @Nested
    class Authoring {

        /** Two saves carrying the same version must queue on the row, not both pass the check and replace the cards. */
        @Test
        void locksTheSetBeforeReplacingItsCards() {
            when(setRepo.findById(set.getId())).thenReturn(Optional.of(set));

            service.saveAuthoring(new SaveAuthoringCommand(set.getId(), 0L,
                    new CreateFlashcardSetCommand("toeic-unit-1", "TOEIC Unit 1", "", "TOEIC", "B1"), List.of()));

            InOrder order = inOrder(setRepo, cardRepo);
            order.verify(setRepo).findByIdForUpdate(set.getId());
            order.verify(cardRepo).deleteAllInBatch(any());
        }

        /** The save writes the set, so the autosave of it the author was typing into is obsolete. */
        @Test
        void dropsTheAuthorsAutosaveDraftOfTheSetItSaved() {
            when(setRepo.findById(set.getId())).thenReturn(Optional.of(set));

            service.saveAuthoring(saveAt(0L));

            verify(authoringDrafts).discard(DraftContentType.FLASHCARD_SET, set.getId(), authorId);
        }

        /** A new set has no id when the editor autosaves it, so it is the author's "new" draft that goes. */
        @Test
        void dropsTheAuthorsNewSetAutosaveDraftWhenItCreatesTheSet() {
            when(setRepo.findById(set.getId())).thenReturn(Optional.of(set));
            when(setRepo.save(any())).thenReturn(set);

            service.saveAuthoring(new SaveAuthoringCommand(null, null, METADATA, List.of()));

            verify(authoringDrafts).discard(DraftContentType.FLASHCARD_SET, null, authorId);
        }

        @Test
        void keepsTheAutosaveDraftWhenTheSaveIsRefused() {
            assertThatThrownBy(() -> service.saveAuthoring(saveAt(7L))).isInstanceOf(ConflictException.class)
                    .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("CONTENT_CHANGED");

            verifyNoInteractions(authoringDrafts);
        }

        private SaveAuthoringCommand saveAt(long version) {
            return new SaveAuthoringCommand(set.getId(), version, METADATA, List.of());
        }

        @Test
        void readsTheDetailWithoutLockingTheSet() {
            when(setRepo.findById(set.getId())).thenReturn(Optional.of(set));

            service.authoringDetail(set.getId());

            verify(setRepo, never()).findByIdForUpdate(any());
        }
    }
}
