package com.englow3.dictation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import com.englow3.authoringdraft.api.AuthoringDrafts;
import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.dictation.dto.command.AddDictationSentencesCommand.NewSentence;
import com.englow3.dictation.dto.command.AddDictationSentencesCommand;
import com.englow3.dictation.dto.command.CreateDictationLessonCommand;
import com.englow3.dictation.dto.command.SaveAuthoringCommand;
import com.englow3.dictation.entity.DictationLesson;
import com.englow3.dictation.entity.DictationLessonStatus;
import com.englow3.dictation.entity.DictationSentence;
import com.englow3.dictation.helper.DictationScorer;
import com.englow3.dictation.repository.DictationLessonRepository;
import com.englow3.dictation.repository.DictationSentenceRepository;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.UserDirectory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Authoring dictation lessons. The flashcard equivalent was already covered; this is the second of the two, and the
 * only one whose sentences carry a hint that has to agree with how the answer is later marked.
 */
class AdminDictationServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-26T10:00:00Z"), ZoneOffset.UTC);
    private static final CreateDictationLessonCommand METADATA = new CreateDictationLessonCommand("airport",
            "At the airport", "travel", "A2");

    private final DictationLessonRepository lessonRepo = mock(DictationLessonRepository.class);
    private final DictationSentenceRepository sentenceRepo = mock(DictationSentenceRepository.class);
    private final UserDirectory userDirectory = mock(UserDirectory.class);
    private final CurrentUser currentUser = mock(CurrentUser.class);

    private final AuthoringDrafts authoringDrafts = mock(AuthoringDrafts.class);

    private final AdminDictationService service = new AdminDictationService(lessonRepo, sentenceRepo, userDirectory,
            authoringDrafts, currentUser, JsonMapper.builderWithJackson2Defaults().build(), CLOCK,
            mock(PresignedUrlResolver.class));

    private final UUID adminId = UUID.randomUUID();
    private DictationLesson lesson;

    @BeforeEach
    void setUp() {
        lesson = DictationLesson.draft("airport", "At the airport", "travel", "A2", adminId, Instant.now());

        when(userDirectory.requireCurrentUserId()).thenReturn(adminId);
        when(lessonRepo.findByIdForUpdate(lesson.getId())).thenReturn(Optional.of(lesson));
        when(lessonRepo.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(sentenceRepo.findByDictationLessonIdOrderByOrderNo(any())).thenReturn(List.of());
        when(sentenceRepo.countByDictationLessonId(any())).thenReturn(0L);
    }

    private List<DictationSentence> addOneSentence(String text) {
        service.addSentences(new AddDictationSentencesCommand(lesson.getId(),
                List.of(new NewSentence(text, "Bản dịch.", "dictation/airport/1.mp3", 4, null, null, null))));

        ArgumentCaptor<List<DictationSentence>> saved = ArgumentCaptor.captor();
        verify(sentenceRepo).saveAll(saved.capture());

        return saved.getValue();
    }

    @Nested
    class Creating {

        @Test
        void startsANewLessonAsADraft() {
            var result = service.create(new CreateDictationLessonCommand("airport", "At the airport", "travel", "A2"));

            assertThat(result.title()).isEqualTo("At the airport");
            verify(lessonRepo).save(any());
        }

        /** A slug is a URL, and a second lesson answering to the same one would make which lesson a coin toss. */
        @Test
        void refusesASlugAlreadyInUse() {
            when(lessonRepo.existsBySlug("airport")).thenReturn(true);

            assertThatThrownBy(
                    () -> service.create(new CreateDictationLessonCommand("airport", "At the airport", "travel", "A2")))
                            .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                            .isEqualTo("DICTATION_LESSON_SLUG_TAKEN");

            verify(lessonRepo, never()).save(any());
        }

        /**
         * An author is not practising their own lesson, so a per-learner figure here would be a number about nobody.
         */
        @Test
        void reportsNoProgressOnALessonNobodyHasPractised() {
            var result = service.create(new CreateDictationLessonCommand("airport", "At the airport", "travel", "A2"));

            assertThat(result.completedSentenceCount()).isZero();
            assertThat(result.lastPractisedAt()).isNull();
        }
    }

    @Nested
    class AddingSentences {

        /**
         * The hint says how many words to expect, and the marking counts words its own way. Taking the count from the
         * scorer rather than from a split here is what stops a hint that says six over a sentence marked out of seven.
         */
        @Test
        void takesTheWordCountFromTheSameRuleThatMarksTheAnswer() {
            List<DictationSentence> saved = addOneSentence("The cat sat on the mat.");

            assertThat(saved).hasSize(1);
            assertThat(saved.get(0).getHintWordCount())
                    .isEqualTo(DictationScorer.words("The cat sat on the mat.").size()).isEqualTo(6);
        }

        /** Punctuation is not a word to the scorer, so it must not be one to the hint either. */
        @Test
        void doesNotCountPunctuationAsAWord() {
            List<DictationSentence> saved = addOneSentence("Well, - yes!");

            assertThat(saved.get(0).getHintWordCount()).isEqualTo(2);
        }

        /** Appending continues the existing numbering rather than restarting it. */
        @Test
        void numbersNewSentencesAfterTheOnesAlreadyThere() {
            when(sentenceRepo.countByDictationLessonId(lesson.getId())).thenReturn(3L);

            service.addSentences(new AddDictationSentencesCommand(lesson.getId(),
                    List.of(new NewSentence("One.", null, "a.mp3", 2, null, null, null),
                            new NewSentence("Two.", null, "b.mp3", 2, null, null, null))));

            ArgumentCaptor<List<DictationSentence>> saved = ArgumentCaptor.captor();
            verify(sentenceRepo).saveAll(saved.capture());
            assertThat(saved.getValue()).extracting(DictationSentence::getOrderNo).containsExactly(4, 5);
        }

        @Test
        void startsAtOneOnAnEmptyLesson() {
            List<DictationSentence> saved = addOneSentence("The cat sat on the mat.");

            assertThat(saved.get(0).getOrderNo()).isEqualTo(1);
        }

        /** Staff adding to a live lesson would put lines in front of learners that no reviewer has heard. */
        @Test
        void refusesStaffAppendingToAPublishedLesson() {
            lesson.publish(1L, Instant.now());
            when(currentUser.hasRole("ADMIN")).thenReturn(false);

            assertThatThrownBy(() -> service.addSentences(new AddDictationSentencesCommand(lesson.getId(),
                    List.of(new NewSentence("One.", null, "a.mp3", 2, null, null, null)))))
                            .isInstanceOf(ForbiddenException.class).extracting(e -> ((ForbiddenException) e).getCode())
                            .isEqualTo("ACCESS_DENIED");
        }

        @Test
        void refusesAppendingToALessonUnderReview() {
            lesson.submitForReview(1L, Instant.now());
            when(currentUser.hasRole("ADMIN")).thenReturn(true);

            assertThatThrownBy(() -> service.addSentences(new AddDictationSentencesCommand(lesson.getId(),
                    List.of(new NewSentence("One.", null, "a.mp3", 2, null, null, null)))))
                            .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                            .isEqualTo("DICTATION_LESSON_NOT_EDITABLE");
        }

        @Test
        void refusesALessonThatDoesNotExist() {
            UUID unknown = UUID.randomUUID();
            when(lessonRepo.findByIdForUpdate(unknown)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.addSentences(new AddDictationSentencesCommand(unknown, List.of())))
                    .isInstanceOf(NotFoundException.class).extracting(e -> ((NotFoundException) e).getCode())
                    .isEqualTo("NOT_FOUND");
        }
    }

    @Nested
    class Reviewing {

        private void lessonHasSentences(long count) {
            when(sentenceRepo.countByDictationLessonId(lesson.getId())).thenReturn(count);
        }

        /**
         * The count is read now rather than trusted from submission time. Sentences live in another table, so a lesson
         * emptied after it was submitted would otherwise be published with nothing in it.
         */
        @Test
        void refusesToPublishALessonThatHasSinceLostItsSentences() {
            lessonHasSentences(0);

            assertThatThrownBy(() -> service.publish(lesson.getId())).isInstanceOf(ConflictException.class)
                    .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("DICTATION_LESSON_EMPTY");
        }

        @Test
        void publishesALessonWithSentencesInIt() {
            lessonHasSentences(8);

            var result = service.publish(lesson.getId());

            assertThat(result.status()).isEqualTo(DictationLessonStatus.PUBLISHED.name());
            assertThat(result.itemCount()).isEqualTo(8);
        }

        /** The row is locked before the sentences are counted, so a concurrent save cannot change them in between. */
        @Test
        void locksTheLessonBeforeCountingItsSentences() {
            lessonHasSentences(8);

            service.publish(lesson.getId());

            InOrder order = inOrder(lessonRepo, sentenceRepo);
            order.verify(lessonRepo).findByIdForUpdate(lesson.getId());
            order.verify(sentenceRepo, atLeastOnce()).countByDictationLessonId(lesson.getId());
        }

        /** Credited to whoever the token says is reviewing, never to an id the request supplied. */
        @Test
        void recordsTheReviewerFromTheToken() {
            lessonHasSentences(8);
            lesson.submitForReview(8, Instant.now());

            var result = service.approve(lesson.getId());

            assertThat(result.reviewedByUserId()).isEqualTo(adminId);
            assertThat(result.status()).isEqualTo(DictationLessonStatus.PUBLISHED.name());
        }

        @Test
        void keepsTheReasonOnARejection() {
            lessonHasSentences(8);
            lesson.submitForReview(8, Instant.now());

            var result = service.reject(lesson.getId(), "Sentence 3 has no audio.");

            assertThat(result.status()).isEqualTo(DictationLessonStatus.REJECTED.name());
            assertThat(result.reviewNote()).isEqualTo("Sentence 3 has no audio.");
        }

        /**
         * Authoring actions report the review state without loading every sentence to build a figure nobody asked for -
         * the count is one grouped query, not one row per line.
         */
        @Test
        void doesNotReadEverySentenceToReportAReviewDecision() {
            lessonHasSentences(8);

            service.publish(lesson.getId());

            verify(sentenceRepo, never()).findByDictationLessonIdOrderByOrderNo(any());
        }
    }

    @Nested
    class DroppingAutosaveDrafts {

        /** Once the lesson is frozen for review nobody can save into it, so no author's autosave is worth keeping. */
        @Test
        void dropsEveryAuthorsDraftOnceTheLessonIsSentForReview() {
            when(sentenceRepo.countByDictationLessonId(lesson.getId())).thenReturn(8L);

            service.submitForReview(lesson.getId());

            verify(authoringDrafts).discardAll(DraftContentType.DICTATION_LESSON, lesson.getId());
        }

        @Test
        void dropsEveryAuthorsDraftOnceTheLessonIsPublishedStraightFromDraft() {
            when(sentenceRepo.countByDictationLessonId(lesson.getId())).thenReturn(8L);

            service.publish(lesson.getId());

            verify(authoringDrafts).discardAll(DraftContentType.DICTATION_LESSON, lesson.getId());
        }

        @Test
        void dropsEveryAuthorsDraftOnceTheLessonIsArchived() {
            service.archive(lesson.getId());

            verify(authoringDrafts).discardAll(DraftContentType.DICTATION_LESSON, lesson.getId());
        }

        @Test
        void keepsTheDraftsWhenTheLessonCannotBeSentForReview() {
            when(sentenceRepo.countByDictationLessonId(lesson.getId())).thenReturn(0L);

            assertThatThrownBy(() -> service.submitForReview(lesson.getId())).isInstanceOf(ConflictException.class)
                    .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("DICTATION_LESSON_EMPTY");

            verifyNoInteractions(authoringDrafts);
        }

        @Test
        void keepsTheDraftsWhenTheLessonIsAlreadyArchived() {
            lesson.archive();

            assertThatThrownBy(() -> service.archive(lesson.getId())).isInstanceOf(ConflictException.class)
                    .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("ALREADY_ARCHIVED");

            verifyNoInteractions(authoringDrafts);
        }
    }

    @Nested
    class Authoring {

        /** A reviewer who cannot see a draft has no way to review one, so this list is not filtered to published. */
        @Test
        void listsDraftsAlongsideEverythingElse() {
            when(lessonRepo.searchForAuthoring(any(), any(), any()))
                    .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(lesson)));
            when(sentenceRepo.countByLessonIds(anyList())).thenReturn(Map.of(lesson.getId(), 8L));

            var page = service.searchForAuthoring(null, null, org.springframework.data.domain.Pageable.unpaged());

            assertThat(page.getContent()).singleElement()
                    .satisfies(result -> assertThat(result.status()).isEqualTo(DictationLessonStatus.DRAFT.name()));
        }

        /** A lesson with no sentences counts as none rather than falling out of the list. */
        @Test
        void showsALessonWithNoSentencesAsEmpty() {
            when(lessonRepo.searchForAuthoring(any(), any(), any()))
                    .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(lesson)));
            when(sentenceRepo.countByLessonIds(anyList())).thenReturn(Map.of());

            var page = service.searchForAuthoring(null, null, org.springframework.data.domain.Pageable.unpaged());

            assertThat(page.getContent().get(0).itemCount()).isZero();
        }

        /**
         * Two saves carrying the same version must queue on the row, not both pass the check and replace the sentences.
         */
        @Test
        void locksTheLessonBeforeReplacingItsSentences() {
            when(lessonRepo.findById(lesson.getId())).thenReturn(Optional.of(lesson));

            service.saveAuthoring(new SaveAuthoringCommand(lesson.getId(), 0L,
                    new CreateDictationLessonCommand("airport", "At the airport", "travel", "A2"), List.of()));

            InOrder order = inOrder(lessonRepo, sentenceRepo);
            order.verify(lessonRepo).findByIdForUpdate(lesson.getId());
            order.verify(sentenceRepo).deleteAllInBatch(any());
        }

        /** The save writes the lesson, so the autosave of it the author was typing into is obsolete. */
        @Test
        void dropsTheAuthorsAutosaveDraftOfTheLessonItSaved() {
            when(lessonRepo.findById(lesson.getId())).thenReturn(Optional.of(lesson));

            service.saveAuthoring(saveAt(0L));

            verify(authoringDrafts).discard(DraftContentType.DICTATION_LESSON, lesson.getId(), adminId);
        }

        /** A new lesson has no id when the editor autosaves it, so it is the author's "new" draft that goes. */
        @Test
        void dropsTheAuthorsNewLessonAutosaveDraftWhenItCreatesTheLesson() {
            when(lessonRepo.findById(lesson.getId())).thenReturn(Optional.of(lesson));
            when(lessonRepo.save(any())).thenReturn(lesson);

            service.saveAuthoring(new SaveAuthoringCommand(null, null, METADATA, List.of()));

            verify(authoringDrafts).discard(DraftContentType.DICTATION_LESSON, null, adminId);
        }

        @Test
        void keepsTheAutosaveDraftWhenTheSaveIsRefused() {
            assertThatThrownBy(() -> service.saveAuthoring(saveAt(7L))).isInstanceOf(ConflictException.class)
                    .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("CONTENT_CHANGED");

            verifyNoInteractions(authoringDrafts);
        }

        private SaveAuthoringCommand saveAt(long version) {
            return new SaveAuthoringCommand(lesson.getId(), version, METADATA, List.of());
        }

        @Test
        void readsTheDetailWithoutLockingTheLesson() {
            when(lessonRepo.findById(lesson.getId())).thenReturn(Optional.of(lesson));

            service.authoringDetail(lesson.getId());

            verify(lessonRepo, never()).findByIdForUpdate(any());
        }
    }
}
