package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.englow3.exam.dto.command.CreateExamCommand;
import com.englow3.exam.dto.command.ExamDetailCommand;
import com.englow3.exam.dto.command.UpdateExamCommand;
import com.englow3.exam.dto.projection.AdminExamPaperProjection;
import com.englow3.exam.dto.result.ExamResult;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.DifficultyLevel;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamStatus;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.entity.SkillType;
import com.englow3.exam.entity.TargetLevel;
import com.englow3.exam.query.AdminExamPaperQuery;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.service.impl.AdminExamServiceImpl;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.UserDirectory;

class AdminExamServiceTest {

    private static final String EXAM_BUCKET = "exams";

    private final ExamRepository examRepo = mock(ExamRepository.class);
    private final AdminExamPaperQuery examPaperQuery = mock(AdminExamPaperQuery.class);
    private final UserDirectory userDirectory = mock(UserDirectory.class);
    private final PresignedUrlResolver presignedUrls = mock(PresignedUrlResolver.class);
    private final AdminExamService service = new AdminExamServiceImpl(examRepo, examPaperQuery, userDirectory,
            presignedUrls, EXAM_BUCKET, mock(ExamContentService.class), Duration.ofHours(1));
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

        assertThat(service.detail(new ExamDetailCommand(exam.getId())).id()).isEqualTo(exam.getId());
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

        var result = service.detail(new ExamDetailCommand(exam.getId()));
        var resultPart = result.sections().get(0).parts().get(0);
        var resultSet = resultPart.questionSets().get(0);

        assertThat(resultPart.audioUrl()).isEqualTo("https://storage.example/parts-audio");
        assertThat(resultPart.imageUrl()).isEqualTo("https://storage.example/parts-image");
        assertThat(resultSet.audioUrl()).isEqualTo("https://storage.example/sets-audio");
        assertThat(resultSet.imageUrl()).isEqualTo("https://storage.example/sets-image");
    }

    /** The authoring tree is what the editor saves back, so a field missing from it would be dropped on autosave. */
    @Test
    void showsAWrittenResponsesRubricSampleMinimumWordsAndTaskTypeInTheDetailAndTheAuthoringTree() {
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

        var detail = service.detail(new ExamDetailCommand(exam.getId())).sections().get(0).parts().get(0).questionSets()
                .get(0).questions().get(0);
        var authored = service.authoringDetail(exam.getId()).content().sections().get(0).parts().get(0).questionSets()
                .get(0).questions().get(0);

        assertThat(detail.rubricNotes()).isEqualTo("Check every trend");
        assertThat(detail.sampleAnswer()).isEqualTo("The chart shows");
        assertThat(detail.minimumWords()).isEqualTo(150);
        assertThat(detail.taskType()).isEqualTo(ResponseTaskType.TASK_1);
        assertThat(authored.rubricNotes()).isEqualTo("Check every trend");
        assertThat(authored.sampleAnswer()).isEqualTo("The chart shows");
        assertThat(authored.minimumWords()).isEqualTo(150);
        assertThat(authored.taskType()).isEqualTo(ResponseTaskType.TASK_1);
    }

    @Test
    void editsThePaperItWasGiven() {
        Exam exam = draft();
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));

        ExamResult result = service.update(new UpdateExamCommand(exam.getId(), "TOEIC Practice Test 2", "Revised",
                ExamType.MOCK, CertificateType.TOEIC, CertificateVariant.LR, TargetLevel.B2, 7200,
                new BigDecimal("200.00"), new BigDecimal("650.0"), null));

        assertThat(result.title()).isEqualTo("TOEIC Practice Test 2");
        assertThat(result.targetLevel()).isEqualTo(TargetLevel.B2);
        assertThat(result.status()).isEqualTo(ExamStatus.DRAFT);
    }

    @Test
    void setsAndThenClearsTheSubmissionWindowWhenEditingADraft() {
        Exam exam = draft();
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));

        ExamResult withWindow = service.update(updateCommand(exam, 7 * 24 * 3600));
        ExamResult cleared = service.update(updateCommand(exam, null));

        assertThat(withWindow.submissionWindowSeconds()).isEqualTo(604_800);
        assertThat(cleared.submissionWindowSeconds()).isNull();
    }

    @Test
    void createsADraftWithItsSubmissionWindow() {
        when(examRepo.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        CreateExamCommand base = command();

        ExamResult result = service.create(new CreateExamCommand(base.title(), base.description(), base.examType(),
                base.certificateType(), base.certificateVariant(), base.targetLevel(), base.durationSeconds(),
                base.maxRawScore(), base.passScore(), 7 * 24 * 3600));

        assertThat(result.submissionWindowSeconds()).isEqualTo(604_800);
    }

    @Test
    void refusesASubmissionWindowThePaperCannotTake() {
        Exam exam = draft();
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));

        assertThatThrownBy(() -> service.update(updateCommand(exam, 60))).isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getCode()).isEqualTo("EXAM_SUBMISSION_WINDOW_INVALID");
    }

    private static UpdateExamCommand updateCommand(Exam exam, Integer windowSeconds) {
        return new UpdateExamCommand(exam.getId(), exam.getTitle(), exam.getDescription(), exam.getExamType(),
                exam.getCertificateType(), exam.getCertificateVariant(), exam.getTargetLevel(),
                exam.getDurationSeconds(), exam.getMaxRawScore(), exam.getPassScore(), windowSeconds);
    }

    @Test
    void failsToLoadAPaperThatDoesNotExist() {
        UUID missing = UUID.randomUUID();
        when(examPaperQuery.loadForAdmin(missing)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.detail(new ExamDetailCommand(missing))).isInstanceOf(NotFoundException.class)
                .extracting(e -> ((NotFoundException) e).getCode()).isEqualTo("EXAM_NOT_FOUND");
    }

    @Test
    void failsToEditAPaperThatDoesNotExist() {
        UUID missing = UUID.randomUUID();
        when(examRepo.findById(missing)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(new UpdateExamCommand(missing, "x", "y", ExamType.MOCK, null, null,
                null, 60, BigDecimal.ONE, null, null))).isInstanceOf(NotFoundException.class)
                        .extracting(e -> ((NotFoundException) e).getCode()).isEqualTo("EXAM_NOT_FOUND");
    }

    static Exam draft() {
        CreateExamCommand command = command();
        return Exam.draft(command.title(), command.description(), command.examType(), command.certificateType(),
                command.certificateVariant(), command.targetLevel(), command.durationSeconds(), command.maxRawScore(),
                command.passScore(), UUID.randomUUID());
    }

    private static CreateExamCommand command() {
        return new CreateExamCommand("TOEIC Practice Test 1", "Two skills, seven parts", ExamType.MOCK,
                CertificateType.TOEIC, CertificateVariant.LR, TargetLevel.B1, 7200, new BigDecimal("200.00"),
                new BigDecimal("600.0"), null);
    }
}
