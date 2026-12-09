package com.englow3.exam.service;

import java.time.Instant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.englow3.authoringdraft.api.AuthoringDrafts;
import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.exam.dto.command.CreateExamCommand;
import com.englow3.exam.dto.command.SaveAuthoringCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand;
import com.englow3.exam.dto.projection.AdminExamPaperProjection;
import com.englow3.exam.dto.result.ExamResult;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.DifficultyLevel;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.entity.SkillType;
import com.englow3.exam.entity.TargetLevel;
import com.englow3.exam.query.AdminExamPaperQuery;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.UserDirectory;

class AdminExamServiceTest {

    private static final String EXAM_BUCKET = "exams";

    private final ExamRepository examRepo = mock(ExamRepository.class);
    private final AdminExamPaperQuery examPaperQuery = mock(AdminExamPaperQuery.class);
    private final UserDirectory userDirectory = mock(UserDirectory.class);
    private final PresignedUrlResolver presignedUrls = mock(PresignedUrlResolver.class);
    private final AuthoringDrafts authoringDrafts = mock(AuthoringDrafts.class);
    private final AdminExamService service = new AdminExamService(examRepo, examPaperQuery, userDirectory,
            authoringDrafts, presignedUrls, EXAM_BUCKET, mock(ExamContentService.class), Duration.ofHours(1),
            Clock.systemUTC());
    private final UUID adminId = UUID.randomUUID();

    @BeforeEach
    void passTheGate() {
        when(userDirectory.requireCurrentUserId()).thenReturn(adminId);
        when(examRepo.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void stampsTheDraftWithTheAdminsOwnUserId() {
        ExamResult result = service.create(command());

        ArgumentCaptor<Exam> saved = ArgumentCaptor.forClass(Exam.class);
        verify(examRepo).save(saved.capture());
        assertThat(saved.getValue().getCreatedByUserId()).isEqualTo(adminId);
        assertThat(result.id()).isEqualTo(saved.getValue().getId());
    }

    @Test
    void handsBackThePaperTheQueryLoaded() {
        Exam exam = draft();
        when(examPaperQuery.loadForAdmin(exam.getId()))
                .thenReturn(Optional.of(new AdminExamPaperProjection(exam, List.of())));

        assertThat(service.authoringDetail(exam.getId()).id()).isEqualTo(exam.getId());
    }

    @Test
    void resolvesPaperMediaIntoApplicationResults() {
        Exam exam = draft();
        var option = new AdminExamPaperProjection.Option(UUID.randomUUID(), "option", 1, true, "because");
        var question = new AdminExamPaperProjection.Question(UUID.randomUUID(), QuestionType.SINGLE_CHOICE, "question",
                DifficultyLevel.MEDIUM, SkillType.READING, null, 1, BigDecimal.ONE, "explanation", null,
                List.of(option), List.of(), List.of(), null, null, null, null);
        var questionSet = new AdminExamPaperProjection.QuestionSet(UUID.randomUUID(), "set", null, 1, null,
                "sets/audio.mp3", "sets/image.png", null, List.of(question), List.of());
        var part = new AdminExamPaperProjection.Part(UUID.randomUUID(), 1, "part", null, null, "parts/audio.mp3",
                "parts/image.png", List.of(questionSet));
        var section = new AdminExamPaperProjection.Section(UUID.randomUUID(), SectionType.LISTENING, 1, BigDecimal.ONE,
                false, null, List.of(part));
        when(examPaperQuery.loadForAdmin(exam.getId()))
                .thenReturn(Optional.of(new AdminExamPaperProjection(exam, List.of(section))));
        when(presignedUrls.resolve(EXAM_BUCKET, "parts/audio.mp3", Duration.ofHours(1)))
                .thenReturn("https://storage.example/parts-audio");
        when(presignedUrls.resolve(EXAM_BUCKET, "parts/image.png", Duration.ofHours(1)))
                .thenReturn("https://storage.example/parts-image");
        when(presignedUrls.resolve(EXAM_BUCKET, "sets/audio.mp3", Duration.ofHours(1)))
                .thenReturn("https://storage.example/sets-audio");
        when(presignedUrls.resolve(EXAM_BUCKET, "sets/image.png", Duration.ofHours(1)))
                .thenReturn("https://storage.example/sets-image");

        var result = service.authoringDetail(exam.getId());
        var resultPart = result.content().sections().get(0).parts().get(0);
        var resultSet = resultPart.questionSets().get(0);

        assertThat(resultPart.audioObjectKey()).isEqualTo("parts/audio.mp3");
        assertThat(resultSet.imageObjectKey()).isEqualTo("sets/image.png");
        assertThat(result.media()).containsEntry("parts/audio.mp3", "https://storage.example/parts-audio")
                .containsEntry("parts/image.png", "https://storage.example/parts-image")
                .containsEntry("sets/audio.mp3", "https://storage.example/sets-audio")
                .containsEntry("sets/image.png", "https://storage.example/sets-image");
    }

    /** The authoring tree is what the editor saves back, so a field missing from it would be dropped on autosave. */
    @Test
    void showsAWrittenResponsesRubricSampleMinimumWordsAndTaskTypeInTheAuthoringTree() {
        Exam exam = draft();
        var question = new AdminExamPaperProjection.Question(UUID.randomUUID(), QuestionType.WRITTEN_RESPONSE,
                "Describe the chart", DifficultyLevel.MEDIUM, SkillType.WRITING, null, 1, BigDecimal.ONE, null, null,
                List.of(), List.of(), List.of(), "Check every trend", "The chart shows", 150, ResponseTaskType.TASK_1);
        var questionSet = new AdminExamPaperProjection.QuestionSet(UUID.randomUUID(), null, null, 1, null, null, null,
                null, List.of(question), List.of());
        var part = new AdminExamPaperProjection.Part(UUID.randomUUID(), 1, "Task 1", null, null, null, null,
                List.of(questionSet));
        var section = new AdminExamPaperProjection.Section(UUID.randomUUID(), SectionType.WRITING, 1, BigDecimal.ONE,
                true, null, List.of(part));
        when(examPaperQuery.loadForAdmin(exam.getId()))
                .thenReturn(Optional.of(new AdminExamPaperProjection(exam, List.of(section))));

        var authored = service.authoringDetail(exam.getId()).content().sections().get(0).parts().get(0).questionSets()
                .get(0).questions().get(0);

        assertThat(authored.rubricNotes()).isEqualTo("Check every trend");
        assertThat(authored.sampleAnswer()).isEqualTo("The chart shows");
        assertThat(authored.minimumWords()).isEqualTo(150);
        assertThat(authored.taskType()).isEqualTo(ResponseTaskType.TASK_1);
    }

    @Test
    void createsADraftWithItsSubmissionWindow() {
        CreateExamCommand base = command();

        ExamResult result = service.create(withWindow(base, 7 * 24 * 3600));

        assertThat(result.submissionWindowSeconds()).isEqualTo(604_800);
    }

    @Test
    void setsAndThenClearsTheSubmissionWindowWhenSavingADraftsAuthoring() {
        Exam exam = draft();
        stubPaper(exam);

        var withWindow = service.saveAuthoring(save(exam, withWindow(command(), 7 * 24 * 3600)));
        var cleared = service.saveAuthoring(save(exam, withWindow(command(), null)));

        assertThat(withWindow.metadata().submissionWindowSeconds()).isEqualTo(604_800);
        assertThat(cleared.metadata().submissionWindowSeconds()).isNull();
    }

    @Test
    void refusesASubmissionWindowThePaperCannotTake() {
        Exam exam = draft();
        stubPaper(exam);

        assertThatThrownBy(() -> service.saveAuthoring(save(exam, withWindow(command(), 60))))
                .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                .isEqualTo("EXAM_SUBMISSION_WINDOW_INVALID");
    }

    @Test
    void refusesAnAuthoringValidationWhoseWindowThePaperCannotTake() {
        assertThatThrownBy(() -> service.validateAuthoring(new SaveAuthoringCommand(null, null,
                withWindow(command(), 60), new UpdateExamContentCommand(UUID.randomUUID(), List.of()))))
                        .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                        .isEqualTo("EXAM_SUBMISSION_WINDOW_INVALID");
    }

    /** A save writes the paper, so it takes the row lock; a media check only reads it and must not queue behind one. */
    @Test
    void locksThePaperToSaveItsAuthoringButNotToCheckMediaAccess() {
        Exam exam = draft();
        stubPaper(exam);
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));

        service.saveAuthoring(save(exam, command()));
        verify(examRepo).findByIdForUpdate(exam.getId());
        verify(examRepo, never()).findById(exam.getId());

        service.requireMediaAccess(exam.getId());
        verify(examRepo).findById(exam.getId());
        verify(examRepo, times(1)).findByIdForUpdate(exam.getId());
    }

    /** The save writes the paper, so the autosave of it the author was typing into is obsolete. */
    @Test
    void dropsTheAuthorsAutosaveDraftOfThePaperItSaved() {
        Exam exam = draft();
        stubPaper(exam);

        service.saveAuthoring(save(exam, command()));

        verify(authoringDrafts).discard(DraftContentType.EXAM, exam.getId(), adminId);
    }

    /** A new paper has no id when the editor autosaves it, so it is the author's "new" draft that goes. */
    @Test
    void dropsTheAuthorsNewPaperAutosaveDraftWhenItCreatesThePaper() {
        Exam created = draft();
        when(examRepo.save(any())).thenReturn(created);
        stubPaper(created);

        service.saveAuthoring(
                new SaveAuthoringCommand(null, null, command(), new UpdateExamContentCommand(null, List.of())));

        verify(authoringDrafts).discard(DraftContentType.EXAM, null, adminId);
    }

    @Test
    void keepsTheAutosaveDraftWhenTheSaveIsRefused() {
        Exam exam = draft();
        stubPaper(exam);

        assertThatThrownBy(() -> service.saveAuthoring(new SaveAuthoringCommand(exam.getId(), 7L, command(),
                new UpdateExamContentCommand(exam.getId(), List.of())))).isInstanceOf(ConflictException.class)
                        .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("CONTENT_CHANGED");

        verifyNoInteractions(authoringDrafts);
    }

    private void stubPaper(Exam exam) {
        when(examRepo.findByIdForUpdate(exam.getId())).thenReturn(Optional.of(exam));
        when(examPaperQuery.loadForAdmin(exam.getId()))
                .thenReturn(Optional.of(new AdminExamPaperProjection(exam, List.of())));
    }

    private static SaveAuthoringCommand save(Exam exam, CreateExamCommand metadata) {
        return new SaveAuthoringCommand(exam.getId(), 0L, metadata,
                new UpdateExamContentCommand(exam.getId(), List.of()));
    }

    private static CreateExamCommand withWindow(CreateExamCommand base, Integer windowSeconds) {
        return new CreateExamCommand(base.title(), base.description(), base.examType(), base.certificateType(),
                base.certificateVariant(), base.targetLevel(), base.durationSeconds(), base.maxRawScore(),
                base.passScore(), windowSeconds, null);
    }

    @Test
    void failsToLoadAPaperThatDoesNotExist() {
        UUID missing = UUID.randomUUID();
        when(examPaperQuery.loadForAdmin(missing)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.authoringDetail(missing)).isInstanceOf(NotFoundException.class)
                .extracting(e -> ((NotFoundException) e).getCode()).isEqualTo("NOT_FOUND");
    }

    static Exam draft() {
        CreateExamCommand command = command();
        return Exam.draft(command.title(), command.description(), command.examType(), command.certificateType(),
                command.certificateVariant(), command.targetLevel(), command.durationSeconds(), command.maxRawScore(),
                command.passScore(), UUID.randomUUID(), Instant.now());
    }

    private static CreateExamCommand command() {
        return new CreateExamCommand("TOEIC Practice Test 1", "Two skills, seven parts", ExamType.MOCK,
                CertificateType.TOEIC, CertificateVariant.LR, TargetLevel.B1, 7200, new BigDecimal("200.00"),
                new BigDecimal("600.0"), null, null);
    }
}
