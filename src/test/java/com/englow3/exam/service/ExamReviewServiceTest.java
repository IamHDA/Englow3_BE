package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.englow3.authoringdraft.api.AuthoringDrafts;
import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.exam.dto.command.ApproveExamCommand;
import com.englow3.exam.dto.command.ArchiveExamCommand;
import com.englow3.exam.dto.command.PublishExamCommand;
import com.englow3.exam.dto.command.SubmitExamForReviewCommand;
import com.englow3.exam.dto.result.ExamResult;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamStatus;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.entity.TargetLevel;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.repository.QuestionRepository;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.UserDirectory;

class ExamReviewServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-26T10:00:00Z"), ZoneOffset.UTC);

    private final ExamRepository examRepo = mock(ExamRepository.class);
    private final QuestionRepository questionRepo = mock(QuestionRepository.class);
    private final com.englow3.exam.query.ExamBlueprintQuery blueprint = mock(
            com.englow3.exam.query.ExamBlueprintQuery.class);
    private final AuthoringDrafts authoringDrafts = mock(AuthoringDrafts.class);
    private final ExamReviewService service = new ExamReviewService(examRepo, questionRepo, mock(UserDirectory.class),
            authoringDrafts, CLOCK, blueprint);

    @BeforeEach
    void completeQuestions() {
        when(questionRepo.findIncompleteQuestionOrderNos(any())).thenReturn(List.of());
        var parts = new java.util.ArrayList<com.englow3.exam.query.ExamBlueprintQuery.Part>();
        UUID listening = UUID.randomUUID(), reading = UUID.randomUUID();
        int[] counts = { 6, 25, 39, 30, 30, 16, 54 };
        for (int i = 0; i < 7; i++)
            parts.add(new com.englow3.exam.query.ExamBlueprintQuery.Part(i < 4 ? listening : reading,
                    i < 4 ? "LISTENING" : "READING", i < 4 ? 2700 : 4500, i + 1, counts[i],
                    BigDecimal.valueOf(counts[i]), true, true));
        when(blueprint.load(any())).thenReturn(parts);
    }

    @Test
    void publishesWithTheFiguresItReadFromTheRepository() {
        Exam exam = AdminExamServiceTest.draft();
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.countSections(exam.getId())).thenReturn(2L);
        when(examRepo.countQuestions(exam.getId())).thenReturn(200L);
        when(examRepo.sumSectionScores(exam.getId())).thenReturn(new BigDecimal("200.00"));

        ExamResult result = service.publish(new PublishExamCommand(exam.getId()));

        assertThat(result.status()).isEqualTo(ExamStatus.PUBLISHED);
    }

    /**
     * The figures are read under the paper's row lock: a save that lands between the two would publish unseen content.
     */
    @Test
    void takesThePaperLockBeforeReadingTheFiguresItValidatesAgainst() {
        Exam exam = AdminExamServiceTest.draft();
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.countSections(exam.getId())).thenReturn(2L);
        when(examRepo.countQuestions(exam.getId())).thenReturn(200L);
        when(examRepo.sumSectionScores(exam.getId())).thenReturn(new BigDecimal("200.00"));

        service.publish(new PublishExamCommand(exam.getId()));

        var order = inOrder(examRepo);
        order.verify(examRepo).findByIdForUpdate(exam.getId());
        order.verify(examRepo).countSections(exam.getId());
        verify(examRepo, never()).findById(any());
    }

    private static Exam productiveDraft() {
        return Exam.draft("English Writing 1", "General English", ExamType.PLACEMENT, null, null, TargetLevel.B1, 3600,
                new BigDecimal("200.00"), null, UUID.randomUUID(), Instant.now());
    }

    /** The author sets a Writing or Speaking clock; a section without one is refused at every step, never filled in. */
    @Test
    void refusesEveryStepWhileAWritingOrSpeakingSectionHasNoClockOfItsOwn() {
        Exam draft = productiveDraft();
        draft.allowSittingsOver(7 * 24 * 3600);
        Exam pending = productiveDraft();
        pending.submitForReview(2, 200, new BigDecimal("200.00"), List.of(), 0, CLOCK.instant());
        for (Exam exam : List.of(draft, pending)) {
            when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));
            when(examRepo.countSections(exam.getId())).thenReturn(2L);
            when(examRepo.countQuestions(exam.getId())).thenReturn(200L);
            when(examRepo.sumSectionScores(exam.getId())).thenReturn(new BigDecimal("200.00"));
            when(examRepo.countProductiveSections(exam.getId())).thenReturn(2L);
            when(examRepo.findProductiveSectionTypesWithoutClock(exam.getId()))
                    .thenReturn(List.of(SectionType.WRITING, SectionType.SPEAKING));
        }

        for (var step : List.<org.junit.jupiter.api.function.Executable> of(
                () -> service.submitForReview(new SubmitExamForReviewCommand(draft.getId())),
                () -> service.publish(new PublishExamCommand(draft.getId())),
                () -> service.approve(new ApproveExamCommand(pending.getId())))) {
            assertThatThrownBy(step::execute).isInstanceOf(ConflictException.class)
                    .hasMessageContaining("WRITING, SPEAKING").extracting(e -> ((ConflictException) e).getCode())
                    .isEqualTo("EXAM_SECTION_TIME_REQUIRED");
        }
        assertThat(draft.getStatus()).isEqualTo(ExamStatus.DRAFT);
        assertThat(pending.getStatus()).isEqualTo(ExamStatus.PENDING_REVIEW);
    }

    /** No certificate, or not a mock: the section clocks are the author's, and the IELTS blueprint is not consulted. */
    @Test
    void aPaperOutsideTheIeltsBlueprintPublishesOnceItsProductiveSectionsHaveClocks() {
        Exam exam = productiveDraft();
        exam.allowSittingsOver(7 * 24 * 3600);
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.countSections(exam.getId())).thenReturn(1L);
        when(examRepo.countQuestions(exam.getId())).thenReturn(2L);
        when(examRepo.sumSectionScores(exam.getId())).thenReturn(new BigDecimal("200.00"));
        when(examRepo.countProductiveSections(exam.getId())).thenReturn(1L);
        when(examRepo.findProductiveSectionTypesWithoutClock(exam.getId())).thenReturn(List.of());

        assertThat(service.publish(new PublishExamCommand(exam.getId())).status()).isEqualTo(ExamStatus.PUBLISHED);
        org.mockito.Mockito.verifyNoInteractions(blueprint);
    }

    /** A TOEIC paper with a Writing or Speaking section is refused even with a clock and a window. */
    @Test
    void refusesAToeicPaperWithAWritingOrSpeakingSection() {
        Exam exam = AdminExamServiceTest.draft();
        exam.allowSittingsOver(7 * 24 * 3600);
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.countSections(exam.getId())).thenReturn(3L);
        when(examRepo.countQuestions(exam.getId())).thenReturn(200L);
        when(examRepo.sumSectionScores(exam.getId())).thenReturn(new BigDecimal("200.00"));
        when(examRepo.countProductiveSections(exam.getId())).thenReturn(1L);

        assertThatThrownBy(() -> service.submitForReview(new SubmitExamForReviewCommand(exam.getId())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("EXAM_TOEIC_LISTENING_READING_ONLY");
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.DRAFT);
    }

    @Test
    void refusesToSendForReviewOrPublishAPaperWithAWritingOrSpeakingSectionAndNoSubmissionWindow() {
        Exam exam = productiveDraft();
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.countSections(exam.getId())).thenReturn(2L);
        when(examRepo.countQuestions(exam.getId())).thenReturn(200L);
        when(examRepo.sumSectionScores(exam.getId())).thenReturn(new BigDecimal("200.00"));
        when(examRepo.countProductiveSections(exam.getId())).thenReturn(1L);

        assertThatThrownBy(() -> service.submitForReview(new SubmitExamForReviewCommand(exam.getId())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("EXAM_PRODUCTIVE_NEEDS_WINDOW");
        assertThatThrownBy(() -> service.publish(new PublishExamCommand(exam.getId())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("EXAM_PRODUCTIVE_NEEDS_WINDOW");
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.DRAFT);
    }

    /** The sections are read again at approval; one added since the paper was sent without a window is refused. */
    @Test
    void refusesToApproveAPaperThatHasSinceGainedAWritingOrSpeakingSectionWithoutASubmissionWindow() {
        Exam exam = productiveDraft();
        exam.submitForReview(2, 200, new BigDecimal("200.00"), List.of(), 0, CLOCK.instant());
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.countSections(exam.getId())).thenReturn(2L);
        when(examRepo.countQuestions(exam.getId())).thenReturn(200L);
        when(examRepo.sumSectionScores(exam.getId())).thenReturn(new BigDecimal("200.00"));
        when(examRepo.countProductiveSections(exam.getId())).thenReturn(1L);

        assertThatThrownBy(() -> service.approve(new ApproveExamCommand(exam.getId())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("EXAM_PRODUCTIVE_NEEDS_WINDOW");
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.PENDING_REVIEW);
    }

    @Test
    void takesAPaperWithAWritingOrSpeakingSectionAndASubmissionWindowThroughReviewAndPublication() {
        Exam exam = productiveDraft();
        exam.allowSittingsOver(7 * 24 * 3600);
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.countSections(exam.getId())).thenReturn(2L);
        when(examRepo.countQuestions(exam.getId())).thenReturn(200L);
        when(examRepo.sumSectionScores(exam.getId())).thenReturn(new BigDecimal("200.00"));
        when(examRepo.countProductiveSections(exam.getId())).thenReturn(2L);

        assertThat(service.submitForReview(new SubmitExamForReviewCommand(exam.getId())).status())
                .isEqualTo(ExamStatus.PENDING_REVIEW);
        assertThat(service.approve(new ApproveExamCommand(exam.getId())).status()).isEqualTo(ExamStatus.PUBLISHED);
    }

    /** A written or spoken question with no task type is reported by the repository as incomplete, like any other. */
    @Test
    void refusesAPaperWhoseProductiveQuestionHasNoTaskTypeEvenWithAWindow() {
        Exam exam = productiveDraft();
        exam.allowSittingsOver(7 * 24 * 3600);
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.countSections(exam.getId())).thenReturn(2L);
        when(examRepo.countQuestions(exam.getId())).thenReturn(200L);
        when(examRepo.sumSectionScores(exam.getId())).thenReturn(new BigDecimal("200.00"));
        when(examRepo.countProductiveSections(exam.getId())).thenReturn(1L);
        when(questionRepo.findIncompleteQuestionOrderNos(exam.getId())).thenReturn(List.of(41));

        assertThatThrownBy(() -> service.submitForReview(new SubmitExamForReviewCommand(exam.getId())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("EXAM_HAS_INCOMPLETE_QUESTION");
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.DRAFT);
        verifyNoInteractions(authoringDrafts);
    }

    /** A section that declares 100 points over questions worth 20 would score every learner at a fifth of the truth. */
    @Test
    void refusesEveryStepOfPublicationWhileASectionIsOffItsScale() {
        Exam exam = AdminExamServiceTest.draft();
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.findSectionOrderNosOffTheirScale(exam.getId())).thenReturn(List.of(2));

        assertThatThrownBy(() -> service.publish(new PublishExamCommand(exam.getId())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("EXAM_SECTION_SCORE_MISMATCH");
        assertThatThrownBy(() -> service.submitForReview(new SubmitExamForReviewCommand(exam.getId())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("EXAM_SECTION_SCORE_MISMATCH");
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.DRAFT);
    }

    @Test
    void archivesThePaperItWasGiven() {
        Exam exam = AdminExamServiceTest.draft();
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));

        assertThat(service.archive(new ArchiveExamCommand(exam.getId())).status()).isEqualTo(ExamStatus.ARCHIVED);
    }

    /** Once the paper is frozen for review nobody can save into it, so no author's autosave of it is worth keeping. */
    @Test
    void dropsEveryAuthorsAutosaveDraftOnceThePaperIsSentForReview() {
        Exam exam = productiveDraft();
        exam.allowSittingsOver(7 * 24 * 3600);
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.countSections(exam.getId())).thenReturn(2L);
        when(examRepo.countQuestions(exam.getId())).thenReturn(200L);
        when(examRepo.sumSectionScores(exam.getId())).thenReturn(new BigDecimal("200.00"));
        when(examRepo.countProductiveSections(exam.getId())).thenReturn(2L);

        service.submitForReview(new SubmitExamForReviewCommand(exam.getId()));

        verify(authoringDrafts).discardAll(DraftContentType.EXAM, exam.getId());
    }

    @Test
    void dropsEveryAuthorsAutosaveDraftOnceThePaperIsPublishedStraightFromDraft() {
        Exam exam = productiveDraft();
        exam.allowSittingsOver(7 * 24 * 3600);
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.countSections(exam.getId())).thenReturn(2L);
        when(examRepo.countQuestions(exam.getId())).thenReturn(200L);
        when(examRepo.sumSectionScores(exam.getId())).thenReturn(new BigDecimal("200.00"));
        when(examRepo.countProductiveSections(exam.getId())).thenReturn(2L);

        service.publish(new PublishExamCommand(exam.getId()));

        verify(authoringDrafts).discardAll(DraftContentType.EXAM, exam.getId());
    }

    @Test
    void dropsEveryAuthorsAutosaveDraftOnceThePaperIsArchived() {
        Exam exam = AdminExamServiceTest.draft();
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));

        service.archive(new ArchiveExamCommand(exam.getId()));

        verify(authoringDrafts).discardAll(DraftContentType.EXAM, exam.getId());
    }

    @Test
    void keepsTheAutosaveDraftsOfAPaperThatIsAlreadyArchived() {
        Exam exam = AdminExamServiceTest.draft();
        exam.archive();
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));

        assertThatThrownBy(() -> service.archive(new ArchiveExamCommand(exam.getId())))
                .isInstanceOf(ConflictException.class);

        verifyNoInteractions(authoringDrafts);
    }

    @Test
    void failsToPublishAPaperThatDoesNotExist() {
        UUID missing = UUID.randomUUID();
        when(examRepo.findByIdForUpdate(missing)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.publish(new PublishExamCommand(missing))).isInstanceOf(NotFoundException.class)
                .extracting(e -> ((NotFoundException) e).getCode()).isEqualTo("NOT_FOUND");
    }
}
