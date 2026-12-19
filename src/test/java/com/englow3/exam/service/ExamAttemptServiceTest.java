package com.englow3.exam.service;

import com.englow3.support.TestExams;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.englow3.exam.dto.command.SaveExamDraftCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.projection.LearnerExamPaperProjection;
import com.englow3.exam.dto.result.ExamAttemptResult;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.DifficultyLevel;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamAttemptDraft;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.entity.SkillType;
import com.englow3.exam.entity.TargetLevel;
import com.englow3.exam.query.ExamGradingQuery.GradingOption;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.query.ExamOutlineQuery;
import com.englow3.exam.query.LearnerExamPaperQuery;
import com.englow3.exam.repository.AttemptAnswerOptionRepository;
import com.englow3.exam.repository.AttemptAnswerRepository;
import com.englow3.exam.repository.ExamAttemptDraftRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.PlacementRecorder;
import com.englow3.user.api.UserDirectory;

class ExamAttemptServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-26T10:00:00Z"), ZoneOffset.UTC);
    private static final Duration WINDOW = Duration.ofDays(7);

    private final ExamRepository examRepo = mock(ExamRepository.class);
    private final ExamAttemptRepository attemptRepo = mock(ExamAttemptRepository.class);
    private final AttemptAnswerRepository answerRepo = mock(AttemptAnswerRepository.class);
    private final AttemptAnswerOptionRepository answerOptionRepo = mock(AttemptAnswerOptionRepository.class);
    private final LearnerExamPaperQuery paperQuery = mock(LearnerExamPaperQuery.class);
    private final ExamGradingQuery gradingQuery = mock(ExamGradingQuery.class);
    private final UserDirectory userDirectory = mock(UserDirectory.class);
    private final PlacementRecorder placementRecorder = mock(PlacementRecorder.class);
    private final PresignedUrlResolver presignedUrls = mock(PresignedUrlResolver.class);
    private final ExamOutlineQuery outlineQuery = mock(ExamOutlineQuery.class);
    private final ExamAttemptDraftRepository draftRepo = mock(ExamAttemptDraftRepository.class);
    private final com.englow3.exam.repository.ScoreConversionRepository conversionRepo = mock(
            com.englow3.exam.repository.ScoreConversionRepository.class);
    private final com.englow3.exam.repository.AttemptSectionResultRepository sectionResultRepo = mock(
            com.englow3.exam.repository.AttemptSectionResultRepository.class);
    private final ExamAttemptScoringService scoring = new ExamAttemptScoringService(examRepo, attemptRepo, answerRepo,
            answerOptionRepo, sectionResultRepo, draftRepo, conversionRepo, gradingQuery, outlineQuery, userDirectory,
            placementRecorder, mock(org.springframework.context.ApplicationEventPublisher.class),
            tools.jackson.databind.json.JsonMapper.builderWithJackson2Defaults().build(), CLOCK,
            new com.englow3.shared.time.StudyCalendar(CLOCK, "Asia/Ho_Chi_Minh"), Duration.ofMinutes(2));
    private final ExamSectionSweepService sweep = mock(ExamSectionSweepService.class);
    private final TransactionTemplate transactions = mock(TransactionTemplate.class);
    private final ExamAttemptService service = new ExamAttemptService(examRepo, attemptRepo, sectionResultRepo,
            gradingQuery, outlineQuery, userDirectory, scoring, sweep, transactions, CLOCK, Duration.ofMinutes(2),
            WINDOW);
    private final ExamAttemptDraftService drafts = new ExamAttemptDraftService(attemptRepo, draftRepo, gradingQuery,
            userDirectory, scoring, tools.jackson.databind.json.JsonMapper.builderWithJackson2Defaults().build(), CLOCK,
            Duration.ofMinutes(2));
    private final ExamAttemptPaperService papers = new ExamAttemptPaperService(attemptRepo, sectionResultRepo,
            paperQuery, gradingQuery, userDirectory, presignedUrls, CLOCK, "exams", Duration.ofHours(1),
            Duration.ofMinutes(2));

    private static final UUID SECTION_ID = UUID.randomUUID();

    /** A question of the paper's one READING section, answered by choosing. */
    private static GradingQuestion graded(UUID id, QuestionType type, BigDecimal maxRawScore, String explanation,
            List<GradingOption> options) {
        return new GradingQuestion(id, type, maxRawScore, explanation, options, SECTION_ID,
                com.englow3.exam.entity.SectionType.READING, List.of(), null, null, null, null);
    }

    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void identifyCaller() {
        when(userDirectory.requireCurrentUserId()).thenReturn(userId);
        when(attemptRepo.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(transactions.execute(any())).thenAnswer(invocation -> ((TransactionCallback<?>) invocation.getArgument(0))
                .doInTransaction(mock(TransactionStatus.class)));
    }

    @Test
    void startsANewAttemptFromThePublishedPaperSnapshot() {
        Exam exam = publishedExam();
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.empty());
        when(examRepo.countQuestions(exam.getId())).thenReturn(2L);

        ExamAttemptResult result = service.start(exam.getId());

        assertThat(result.status()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        assertThat(result.questionCount()).isEqualTo(2);
        assertThat(result.resumed()).isFalse();
        assertThat(result.expiresAt()).isAfter(result.startedAt());
    }

    @Test
    void aPracticeDoesNotBlockStartingAFullAttempt() {
        Exam exam = publishedExam();
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.countQuestions(exam.getId())).thenReturn(2L);
        var practice = ExamAttempt.startPractice(exam, userId, java.util.Set.of(UUID.randomUUID()), 1, BigDecimal.ONE,
                600, CLOCK.instant());
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.PRACTICE, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.of(practice));

        var result = service.start(exam.getId());

        assertThat(result.mode()).isEqualTo(com.englow3.exam.entity.ExamAttemptMode.FULL);
        assertThat(result.id()).isNotEqualTo(practice.getId());
        assertThat(practice.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        verify(attemptRepo, org.mockito.Mockito.atLeastOnce())
                .findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                        com.englow3.exam.entity.ExamAttemptMode.FULL, ExamAttemptStatus.IN_PROGRESS);
    }

    /**
     * What the paper holds, as scoring reads it for the attempt and, for a practice only, as the review reads it again
     * for the numbering. The query narrows a practice to its parts itself, so a test only says what the attempt gets.
     */
    private void paperHolds(Exam exam, ExamAttempt attempt, List<GradingQuestion> questions) {
        when(gradingQuery.load(exam.getId())).thenReturn(questions);
        when(gradingQuery.load(attempt)).thenReturn(questions);
    }

    private ExamAttempt startedPractice(Exam exam, Integer minutes, UUID... partIds) {
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.PRACTICE, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.empty());
        var started = service.start(new com.englow3.exam.dto.command.StartExamAttemptCommand(exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.PRACTICE, Set.of(partIds), minutes, null));
        var saved = org.mockito.ArgumentCaptor.forClass(ExamAttempt.class);
        verify(attemptRepo).save(saved.capture());
        assertThat(saved.getValue().getId()).isEqualTo(started.id());
        return saved.getValue();
    }

    @SuppressWarnings("unchecked")
    private List<AttemptSectionResult> savedSections() {
        var saved = org.mockito.ArgumentCaptor.forClass(Iterable.class);
        verify(sectionResultRepo).saveAll(saved.capture());
        return (List<AttemptSectionResult>) saved.getValue();
    }

    private static GradingQuestion worth(SectionType sectionType, String points) {
        return new GradingQuestion(UUID.randomUUID(), QuestionType.TEXT_ENTRY, new BigDecimal(points), null, List.of(),
                UUID.randomUUID(), sectionType, List.of(), null, null, null, null);
    }

    @Test
    void aPracticeOfAWritingPartIsSectionedWithOnlyThatSectionsRowOutOfTheChosenPartsAndHasADeadline() {
        Exam exam = publishedExam();
        UUID writing = UUID.randomUUID(), other = UUID.randomUUID();
        when(outlineQuery.load(exam.getId())).thenReturn(List.of(
                new ExamOutlineQuery.OutlinePart(writing, UUID.randomUUID(), SectionType.WRITING, 4, 1, "Task 2", 1L,
                        BigDecimal.TEN),
                new ExamOutlineQuery.OutlinePart(other, UUID.randomUUID(), SectionType.LISTENING, 1, 1, "Part 1", 4L,
                        new BigDecimal("4"))));
        when(gradingQuery.load(any(ExamAttempt.class))).thenReturn(List.of(worth(SectionType.WRITING, "10")));

        ExamAttempt practice = startedPractice(exam, null, writing);

        assertThat(practice.isPractice()).isTrue();
        assertThat(practice.getPartIds()).containsExactly(writing);
        assertThat(practice.getQuestionCount()).isEqualTo(1);
        assertThat(practice.getMaxRawScore()).isEqualByComparingTo("10");
        assertThat(practice.deadline()).isEqualTo(practice.getExpiresAt())
                .isEqualTo(CLOCK.instant().plus(ExamAttempt.UNTIMED_PRACTICE_WINDOW));
        assertThat(savedSections()).singleElement().satisfies(section -> {
            assertThat(section.getSectionType()).isEqualTo(SectionType.WRITING);
            assertThat(section.getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
            assertThat(section.getMaxRawScore()).isEqualByComparingTo("10");
            assertThat(section.getQuestionCount()).isEqualTo(1);
            assertThat(section.getExamAttemptId()).isEqualTo(practice.getId());
        });
        // The sections are totalled over what the practice covers, which the query narrows to the chosen parts.
        var asked = org.mockito.ArgumentCaptor.forClass(ExamAttempt.class);
        verify(gradingQuery).load(asked.capture());
        assertThat(asked.getValue().isPractice()).isTrue();
        assertThat(asked.getValue().getPartIds()).containsExactly(writing);
    }

    @Test
    void aTimedPracticeOfASpeakingPartHasItsOwnClockAsTheDeadline() {
        Exam exam = publishedExam();
        UUID speaking = UUID.randomUUID();
        when(outlineQuery.load(exam.getId())).thenReturn(List.of(new ExamOutlineQuery.OutlinePart(speaking,
                UUID.randomUUID(), SectionType.SPEAKING, 4, 2, "Part 2", 1L, BigDecimal.TEN)));
        when(gradingQuery.load(any(ExamAttempt.class))).thenReturn(List.of(worth(SectionType.SPEAKING, "10")));

        ExamAttempt practice = startedPractice(exam, 15, speaking);

        assertThat(practice.getTimeLimitSeconds()).isEqualTo(900);
        assertThat(practice.deadline()).isEqualTo(CLOCK.instant().plusSeconds(900)).isEqualTo(practice.getExpiresAt());
        assertThat(savedSections()).extracting(AttemptSectionResult::getSectionType)
                .containsExactly(SectionType.SPEAKING);
    }

    @Test
    void aPracticeOfListeningAndWritingPartsGetsOneRowForEachSkillItCovers() {
        Exam exam = publishedExam();
        UUID listening = UUID.randomUUID(), writing = UUID.randomUUID();
        when(outlineQuery.load(exam.getId())).thenReturn(List.of(
                new ExamOutlineQuery.OutlinePart(listening, UUID.randomUUID(), SectionType.LISTENING, 1, 1, "Part 1",
                        2L, new BigDecimal("2")),
                new ExamOutlineQuery.OutlinePart(writing, UUID.randomUUID(), SectionType.WRITING, 3, 1, "Task 1", 1L,
                        BigDecimal.TEN)));
        when(gradingQuery.load(any(ExamAttempt.class))).thenReturn(List.of(worth(SectionType.LISTENING, "1"),
                worth(SectionType.LISTENING, "1"), worth(SectionType.WRITING, "10")));

        ExamAttempt practice = startedPractice(exam, null, listening, writing);

        assertThat(practice.getMaxRawScore()).isEqualByComparingTo("12");
        assertThat(savedSections())
                .extracting(AttemptSectionResult::getSectionType, AttemptSectionResult::getQuestionCount)
                .containsExactly(org.assertj.core.api.Assertions.tuple(SectionType.LISTENING, 2),
                        org.assertj.core.api.Assertions.tuple(SectionType.WRITING, 1));
    }

    @Test
    void aPracticeOfListeningAndReadingPartsIsUnchangedHandedInWholeWithNoDeadlineAndNoSectionRows() {
        Exam exam = publishedExam();
        UUID listening = UUID.randomUUID(), reading = UUID.randomUUID();
        when(outlineQuery.load(exam.getId())).thenReturn(List.of(
                new ExamOutlineQuery.OutlinePart(listening, UUID.randomUUID(), SectionType.LISTENING, 1, 1, "Part 1",
                        2L, new BigDecimal("2")),
                new ExamOutlineQuery.OutlinePart(reading, UUID.randomUUID(), SectionType.READING, 2, 1, "Part 5", 1L,
                        BigDecimal.ONE)));

        ExamAttempt practice = startedPractice(exam, 10, listening, reading);

        assertThat(practice.deadline()).isNull();
        assertThat(practice.getExpiresAt()).isEqualTo(CLOCK.instant().plusSeconds(600));
        verifyNoInteractions(sectionResultRepo, gradingQuery);
    }

    @Test
    void aPracticePartOfAnotherPaperIsStillRefusedBeforeAnythingIsWritten() {
        Exam exam = publishedExam();
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(outlineQuery.load(exam.getId())).thenReturn(List.of(outlinePart(UUID.randomUUID(), SectionType.WRITING)));

        assertThatThrownBy(() -> service.start(practiceOf(exam, UUID.randomUUID())))
                .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                .isEqualTo("PART_NOT_IN_EXAM");
        verify(attemptRepo, never()).save(any());
    }

    private static ExamOutlineQuery.OutlinePart outlinePart(UUID id, SectionType sectionType) {
        return new ExamOutlineQuery.OutlinePart(id, UUID.randomUUID(), sectionType, 1, 1, "Part", 2L, BigDecimal.TEN);
    }

    private static com.englow3.exam.dto.command.StartExamAttemptCommand practiceOf(Exam exam, UUID... partIds) {
        return new com.englow3.exam.dto.command.StartExamAttemptCommand(exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.PRACTICE, Set.of(partIds), null, null);
    }

    @Test
    void explicitReplacementCreatesANewAttemptEvenWithTheSameConfiguration() {
        Exam exam = publishedExam();
        var active = ExamAttempt.start(exam, userId, 2, CLOCK.instant());
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.countQuestions(exam.getId())).thenReturn(2L);
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.of(active));
        when(attemptRepo.findByIdForUpdate(active.getId())).thenReturn(Optional.of(active));
        when(gradingQuery.load(exam.getId())).thenReturn(List.of());

        var result = service.start(new com.englow3.exam.dto.command.StartExamAttemptCommand(exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, null, null,
                com.englow3.exam.dto.command.StartExamAttemptCommand.OpenAttempt.REPLACE));

        assertThat(result.id()).isNotEqualTo(active.getId());
        assertThat(result.resumed()).isFalse();
        assertThat(active.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    @Test
    void previewingAnActiveAttemptDoesNotCreateOrFinalizeIt() {
        Exam exam = publishedExam();
        var active = ExamAttempt.start(exam, userId, 2, CLOCK.instant());
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.of(active));
        assertThat(service.activeAttempt(exam.getId(), com.englow3.exam.entity.ExamAttemptMode.FULL))
                .hasValueSatisfying(result -> assertThat(result.id()).isEqualTo(active.getId()));
        assertThat(active.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        verify(attemptRepo, never()).save(any());
    }

    @Test
    void returnsTheExistingUnexpiredAttemptInsteadOfCreatingAnother() {
        Exam exam = publishedExam();
        ExamAttempt active = ExamAttempt.start(exam, userId, 2, Instant.now());
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.of(active));

        ExamAttemptResult result = service.start(exam.getId());

        assertThat(result.id()).isEqualTo(active.getId());
        assertThat(result.resumed()).isTrue();
        verify(attemptRepo, never()).save(any());
    }

    @Test
    void resolvesLearnerPaperMediaAfterTheAccessChecks() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, Instant.now());
        var option = new LearnerExamPaperProjection.Option(UUID.randomUUID(), "option", 1);
        var question = new LearnerExamPaperProjection.Question(UUID.randomUUID(), QuestionType.SINGLE_CHOICE,
                "question", DifficultyLevel.MEDIUM, SkillType.READING, null, 1, BigDecimal.ONE, List.of(option), 1,
                null);
        var questionSet = new LearnerExamPaperProjection.QuestionSet(UUID.randomUUID(), "set", null, 1, null,
                "sets/audio.mp3", "sets/image.png", List.of(question), List.of());
        var part = new LearnerExamPaperProjection.Part(UUID.randomUUID(), 1, "part", null, null, "parts/audio.mp3",
                "parts/image.png", List.of(questionSet));
        var section = new LearnerExamPaperProjection.Section(UUID.randomUUID(), SectionType.LISTENING, 1,
                BigDecimal.ONE, false, null, List.of(part));
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(paperQuery.load(exam.getId()))
                .thenReturn(Optional.of(new LearnerExamPaperProjection(exam, List.of(section))));
        when(presignedUrls.resolve("exams", "parts/audio.mp3", Duration.ofHours(1)))
                .thenReturn("https://storage.example/parts-audio");
        when(presignedUrls.resolve("exams", "parts/image.png", Duration.ofHours(1)))
                .thenReturn("https://storage.example/parts-image");
        when(presignedUrls.resolve("exams", "sets/audio.mp3", Duration.ofHours(1)))
                .thenReturn("https://storage.example/sets-audio");
        when(presignedUrls.resolve("exams", "sets/image.png", Duration.ofHours(1)))
                .thenReturn("https://storage.example/sets-image");

        var result = papers.paperForAttempt(attempt.getId());

        assertThat(result.sections().get(0).parts().get(0).audioUrl()).isEqualTo("https://storage.example/parts-audio");
        assertThat(result.sections().get(0).parts().get(0).questionSets().get(0).imageUrl())
                .isEqualTo("https://storage.example/sets-image");
    }

    /** The result screen labels the first Writing criterion from the task type, so the paper carries it. */
    @Test
    void learnerPaperCarriesTheTaskTypeOfProductiveQuestionsOnly() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, Instant.now());
        var choice = new LearnerExamPaperProjection.Question(UUID.randomUUID(), QuestionType.SINGLE_CHOICE, "choice",
                DifficultyLevel.MEDIUM, SkillType.READING, null, 1, BigDecimal.ONE, List.of(), 0, null);
        var writing = new LearnerExamPaperProjection.Question(UUID.randomUUID(), QuestionType.WRITTEN_RESPONSE, "essay",
                DifficultyLevel.MEDIUM, SkillType.WRITING, null, 2, BigDecimal.ONE, List.of(), 0,
                ResponseTaskType.TASK_2);
        var speaking = new LearnerExamPaperProjection.Question(UUID.randomUUID(), QuestionType.SPOKEN_RESPONSE, "talk",
                DifficultyLevel.MEDIUM, SkillType.SPEAKING, null, 3, BigDecimal.ONE, List.of(), 0,
                ResponseTaskType.PART_2);
        var questionSet = new LearnerExamPaperProjection.QuestionSet(UUID.randomUUID(), "set", null, 1, null, null,
                null, List.of(choice, writing, speaking), List.of());
        var part = new LearnerExamPaperProjection.Part(UUID.randomUUID(), 1, "part", null, null, null, null,
                List.of(questionSet));
        var section = new LearnerExamPaperProjection.Section(UUID.randomUUID(), SectionType.WRITING, 1, BigDecimal.ONE,
                true, null, List.of(part));
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(paperQuery.load(exam.getId()))
                .thenReturn(Optional.of(new LearnerExamPaperProjection(exam, List.of(section))));

        var result = papers.paperForAttempt(attempt.getId());

        assertThat(result.sections().get(0).parts().get(0).questionSets().get(0).questions())
                .extracting(question -> question.taskType())
                .containsExactly(null, ResponseTaskType.TASK_2, ResponseTaskType.PART_2);
    }

    /** Per-section clocks mean nothing if the paper hands over the sections nobody has opened yet. */
    @Test
    void aSectionedPaperHoldsTheContentOfOpenedSectionsOnly() {
        Exam exam = publishedWithWindow();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 2, exam.getMaxRawScore(), WINDOW, CLOCK.instant());
        AttemptSectionResult listening = AttemptSectionResult.notStarted(attempt.getId(), SectionType.LISTENING,
                BigDecimal.ONE, 1);
        AttemptSectionResult reading = AttemptSectionResult.notStarted(attempt.getId(), SectionType.READING,
                BigDecimal.ONE, 1);
        attempt.openSection(listening, 1800, CLOCK.instant());
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(sectionResultRepo.findByExamAttemptId(attempt.getId())).thenReturn(List.of(listening, reading));
        when(paperQuery.load(exam.getId())).thenReturn(Optional.of(new LearnerExamPaperProjection(exam,
                List.of(sectionWithAudio(SectionType.LISTENING, 1), sectionWithAudio(SectionType.READING, 2)))));

        var result = papers.paperForAttempt(attempt.getId());

        assertThat(result.sections()).extracting(section -> section.sectionType())
                .containsExactly(SectionType.LISTENING, SectionType.READING);
        assertThat(result.sections().get(0).parts()).hasSize(1);
        assertThat(result.sections().get(1).parts()).isEmpty();
        verify(presignedUrls, never()).resolve(any(), org.mockito.ArgumentMatchers.eq("READING.mp3"), any());
    }

    @Test
    void anUnsectionedPaperHoldsEverySection() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 2, CLOCK.instant());
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(paperQuery.load(exam.getId())).thenReturn(Optional.of(new LearnerExamPaperProjection(exam,
                List.of(sectionWithAudio(SectionType.LISTENING, 1), sectionWithAudio(SectionType.READING, 2)))));

        var result = papers.paperForAttempt(attempt.getId());

        assertThat(result.sections()).extracting(section -> section.sectionType())
                .containsExactly(SectionType.LISTENING, SectionType.READING);
        verifyNoInteractions(sectionResultRepo);
    }

    /** A section holding one question set with these questions, in the paper's own section id. */
    private static LearnerExamPaperProjection.Section sectionOf(UUID sectionId, SectionType sectionType, int orderNo,
            LearnerExamPaperProjection.Question... questions) {
        var questionSet = new LearnerExamPaperProjection.QuestionSet(UUID.randomUUID(), "set", null, 1, null, null,
                null, List.of(questions), List.of());
        var part = new LearnerExamPaperProjection.Part(UUID.randomUUID(), 1, "part", null, null, null, null,
                List.of(questionSet));
        return new LearnerExamPaperProjection.Section(sectionId, sectionType, orderNo, BigDecimal.ONE, false, null,
                List.of(part));
    }

    private static LearnerExamPaperProjection.Question learnerQuestion(UUID id, QuestionType type, int orderNo,
            int correctOptionCount) {
        return new LearnerExamPaperProjection.Question(id, type, "question", DifficultyLevel.MEDIUM, SkillType.READING,
                null, orderNo, BigDecimal.ONE, List.of(), correctOptionCount, null);
    }

    /**
     * The paper of a full attempt is the whole paper, so it is numbered from itself and the grading query stays shut.
     */
    @Test
    void aFullAttemptsPaperIsNumberedAndLimitedFromWhatWasReadWithoutReadingItAgain() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 3, CLOCK.instant());
        UUID single = UUID.randomUUID(), pickTwo = UUID.randomUUID(), entry = UUID.randomUUID();
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(paperQuery.load(exam.getId())).thenReturn(Optional.of(new LearnerExamPaperProjection(exam,
                List.of(sectionOf(UUID.randomUUID(), SectionType.READING, 1,
                        learnerQuestion(single, QuestionType.SINGLE_CHOICE, 1, 1),
                        learnerQuestion(pickTwo, QuestionType.MULTIPLE_CHOICE, 2, 2),
                        learnerQuestion(entry, QuestionType.TEXT_ENTRY, 3, 0))))));

        var result = papers.paperForAttempt(attempt.getId());

        var questions = result.sections().get(0).parts().get(0).questionSets().get(0).questions();
        assertThat(questions)
                .extracting(question -> question.id(), question -> question.numberFrom(),
                        question -> question.numberTo(), question -> question.choiceLimit())
                .containsExactly(org.assertj.core.api.Assertions.tuple(single, 1, 1, 1),
                        org.assertj.core.api.Assertions.tuple(pickTwo, 2, 3, 2),
                        org.assertj.core.api.Assertions.tuple(entry, 4, 4, 0));
        verifyNoInteractions(gradingQuery);
    }

    /** IELTS numbers each section from 1, which the paper read for the attempt shows by its section ids. */
    @Test
    void anIeltsPapersNumbersRestartInEachSection() {
        Exam exam = publishedIelts(2);
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 2, CLOCK.instant());
        UUID listening = UUID.randomUUID(), reading = UUID.randomUUID();
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(paperQuery.load(exam.getId())).thenReturn(Optional.of(new LearnerExamPaperProjection(exam,
                List.of(sectionOf(listening, SectionType.LISTENING, 1,
                        learnerQuestion(UUID.randomUUID(), QuestionType.SINGLE_CHOICE, 1, 1)),
                        sectionOf(reading, SectionType.READING, 2,
                                learnerQuestion(UUID.randomUUID(), QuestionType.SINGLE_CHOICE, 1, 1))))));

        var result = papers.paperForAttempt(attempt.getId());

        assertThat(result.sections())
                .extracting(section -> section.parts().get(0).questionSets().get(0).questions().get(0).numberFrom())
                .containsExactly(1, 1);
    }

    /** A practice holds its parts alone, so it still reads the whole paper to be numbered as the learner saw it. */
    @Test
    void aPracticePaperHoldsItsPartsAloneButIsNumberedByTheWholePaper() {
        Exam exam = publishedExam();
        UUID partId = UUID.randomUUID();
        ExamAttempt practice = ExamAttempt.startPractice(exam, userId, Set.of(partId), 1, BigDecimal.ONE, 600,
                CLOCK.instant());
        UUID skipped = UUID.randomUUID(), practised = UUID.randomUUID();
        when(attemptRepo.findById(practice.getId())).thenReturn(Optional.of(practice));
        when(paperQuery.load(exam.getId(), practice.getPartIds()))
                .thenReturn(Optional.of(new LearnerExamPaperProjection(exam, List.of(sectionOf(SECTION_ID,
                        SectionType.READING, 1, learnerQuestion(practised, QuestionType.MULTIPLE_CHOICE, 2, 2))))));
        // The skipped question comes first in the paper and the practised one asks for two answers.
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(typed(skipped, "gallery"),
                graded(practised, QuestionType.MULTIPLE_CHOICE, BigDecimal.ONE, null,
                        List.of(new GradingOption(UUID.randomUUID(), true, null),
                                new GradingOption(UUID.randomUUID(), true, null)))));

        var result = papers.paperForAttempt(practice.getId());

        assertThat(result.sections().get(0).parts().get(0).questionSets().get(0).questions()).singleElement()
                .satisfies(question -> {
                    assertThat(question.numberFrom()).isEqualTo(2);
                    assertThat(question.numberTo()).isEqualTo(3);
                    assertThat(question.choiceLimit()).isEqualTo(2);
                });
        verify(gradingQuery).load(exam.getId());
        verifyNoMoreInteractions(gradingQuery);
    }

    /** A handed-in sitting is read back beside its result, long after its clocks and grace have run out. */
    @Test
    void aHandedInSectionedPaperIsReadBackWhole() {
        Exam exam = publishedWithWindow();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 2, exam.getMaxRawScore(), WINDOW,
                CLOCK.instant().minus(Duration.ofDays(3)));
        attempt.score(BigDecimal.ONE, 1, CLOCK.instant().minus(Duration.ofDays(2)));
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(paperQuery.load(exam.getId())).thenReturn(Optional.of(new LearnerExamPaperProjection(exam,
                List.of(sectionWithAudio(SectionType.LISTENING, 1), sectionWithAudio(SectionType.READING, 2)))));

        var result = papers.paperForAttempt(attempt.getId());

        assertThat(result.sections()).allSatisfy(section -> assertThat(section.parts()).hasSize(1));
        verifyNoInteractions(sectionResultRepo);
    }

    @Test
    void theOpenPaperOfASittingPastItsDeadlineIsNotHandedOut() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, CLOCK.instant().minus(Duration.ofDays(3)));
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));

        assertThatThrownBy(() -> papers.paperForAttempt(attempt.getId())).isInstanceOf(ConflictException.class)
                .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("ATTEMPT_EXPIRED");
    }

    private static LearnerExamPaperProjection.Section sectionWithAudio(SectionType sectionType, int orderNo) {
        var part = new LearnerExamPaperProjection.Part(UUID.randomUUID(), 1, "part", null, null, sectionType + ".mp3",
                null, List.of());
        return new LearnerExamPaperProjection.Section(UUID.randomUUID(), sectionType, orderNo, BigDecimal.ONE, false,
                null, List.of(part));
    }

    @Test
    void gradesAndPersistsAnExactSingleChoiceAnswer() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 2, Instant.now());
        UUID questionId = UUID.randomUUID();
        UUID correctOptionId = UUID.randomUUID();
        UUID wrongOptionId = UUID.randomUUID();
        GradingQuestion question = graded(questionId, QuestionType.SINGLE_CHOICE, BigDecimal.ONE,
                "Because it fits the sentence", List.of(new GradingOption(correctOptionId, true, "Correct form"),
                        new GradingOption(wrongOptionId, false, "Wrong tense")));
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        paperHolds(exam, attempt, List.of(question));

        ExamAttemptResult result = scoring.submit(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(questionId, List.of(correctOptionId)))));

        assertThat(result.status()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(result.rawScore()).isEqualByComparingTo("1");
        assertThat(result.correctAnswerCount()).isEqualTo(1);
        assertThat(result.questions()).singleElement().satisfies(review -> {
            assertThat(review.correct()).isTrue();
            assertThat(review.correctOptionIds()).containsExactly(correctOptionId);
            assertThat(review.options()).extracting(option -> option.explanation()).containsExactly("Correct form",
                    "Wrong tense");
        });
        verify(answerRepo).saveAll(any());
        verify(answerOptionRepo).saveAll(any());
        // A full attempt's questions are the whole paper: the review is numbered from them, not from a second load.
        verify(gradingQuery).load(attempt);
        verifyNoMoreInteractions(gradingQuery);
    }

    @Test
    void aScoredFullAttemptsResultReadsThePaperOnceAndNumbersItsQuestionsFromIt() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 2, CLOCK.instant().minusSeconds(60));
        attempt.score(BigDecimal.ONE, 1, CLOCK.instant());
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        // The second question asks for two answers, so it takes numbers 2 and 3.
        GradingQuestion pickTwo = graded(second, QuestionType.MULTIPLE_CHOICE, BigDecimal.ONE, null, List.of(
                new GradingOption(UUID.randomUUID(), true, null), new GradingOption(UUID.randomUUID(), true, null)));
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(gradingQuery.load(attempt)).thenReturn(List.of(typed(first, "museum"), pickTwo));

        ExamAttemptResult result = scoring.result(attempt.getId());

        assertThat(result.questions())
                .extracting(question -> question.questionId(), question -> question.numberFrom(),
                        question -> question.numberTo())
                .containsExactly(org.assertj.core.api.Assertions.tuple(first, 1, 1),
                        org.assertj.core.api.Assertions.tuple(second, 2, 3));
        verify(gradingQuery).load(attempt);
        verifyNoMoreInteractions(gradingQuery);
    }

    @Test
    void aScoredPracticesResultReviewsItsPartsAloneButNumbersThemFromTheWholePaper() {
        Exam exam = publishedExam();
        ExamAttempt practice = ExamAttempt.startPractice(exam, userId, Set.of(UUID.randomUUID()), 1, BigDecimal.ONE,
                null, CLOCK.instant().minusSeconds(60));
        practice.score(BigDecimal.ONE, 1, CLOCK.instant());
        UUID skipped = UUID.randomUUID(), practised = UUID.randomUUID();
        when(attemptRepo.findByIdForUpdate(practice.getId())).thenReturn(Optional.of(practice));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(gradingQuery.load(practice)).thenReturn(List.of(typed(practised, "museum")));
        when(gradingQuery.load(exam.getId()))
                .thenReturn(List.of(typed(skipped, "gallery"), typed(practised, "museum")));

        ExamAttemptResult result = scoring.result(practice.getId());

        assertThat(result.questions()).singleElement().satisfies(question -> {
            assertThat(question.questionId()).isEqualTo(practised);
            assertThat(question.numberFrom()).isEqualTo(2);
            assertThat(question.numberTo()).isEqualTo(2);
        });
    }

    @Test
    void rejectsAnOptionThatDoesNotBelongToTheQuestion() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, Instant.now());
        UUID questionId = UUID.randomUUID();
        GradingQuestion question = graded(questionId, QuestionType.SINGLE_CHOICE, BigDecimal.ONE, null,
                List.of(new GradingOption(UUID.randomUUID(), true, null)));
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        paperHolds(exam, attempt, List.of(question));

        assertThatThrownBy(() -> scoring.submit(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(questionId, List.of(UUID.randomUUID()))))))
                        .isInstanceOf(BadRequestException.class)
                        .extracting(error -> ((BadRequestException) error).getCode())
                        .isEqualTo("OPTION_NOT_IN_QUESTION");

        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void hidesAnAttemptOwnedByAnotherUser() {
        Exam exam = publishedExam();
        ExamAttempt someoneElsesAttempt = ExamAttempt.start(exam, UUID.randomUUID(), 1, Instant.now());
        when(attemptRepo.findByIdForUpdate(someoneElsesAttempt.getId())).thenReturn(Optional.of(someoneElsesAttempt));

        assertThatThrownBy(() -> scoring.result(someoneElsesAttempt.getId())).isInstanceOf(NotFoundException.class)
                .extracting(error -> ((NotFoundException) error).getCode()).isEqualTo("NOT_FOUND");
    }

    @Test
    void ignoresLatePayloadAndFinalizesSavedAnswersExactlyOnce() throws Exception {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1,
                CLOCK.instant().minusSeconds(7200).minus(ExamAttempt.HAND_IN_GRACE));
        UUID questionId = UUID.randomUUID(), correct = UUID.randomUUID(), wrong = UUID.randomUUID();
        var question = graded(questionId, QuestionType.SINGLE_CHOICE, BigDecimal.ONE, null,
                List.of(new GradingOption(correct, true, null), new GradingOption(wrong, false, null)));
        var draft = ExamAttemptDraft.empty(attempt.getId(), CLOCK.instant().minusSeconds(1));
        draft.replace(0, tools.jackson.databind.json.JsonMapper.builderWithJackson2Defaults().build()
                .writeValueAsString(List.of(new SubmittedAnswer(questionId, List.of(correct)))),
                CLOCK.instant().minusSeconds(1));
        when(draftRepo.findById(attempt.getId())).thenReturn(Optional.of(draft));
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        paperHolds(exam, attempt, List.of(question));
        var result = scoring.submit(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(questionId, List.of(wrong)))));
        assertThat(result.rawScore()).isEqualByComparingTo("1");
        assertThat(result.submittedAt()).isEqualTo(attempt.getExpiresAt());
        scoring.finalizeExpired(attempt.getId());
        scoring.result(attempt.getId());
        scoring.submit(new SubmitExamAttemptCommand(attempt.getId(), List.of()));
        verify(answerRepo, org.mockito.Mockito.times(1)).saveAll(any());
        verify(answerOptionRepo, org.mockito.Mockito.times(1)).saveAll(any());
    }

    /** A sitting seen until its clock ran out 5 seconds ago, whose draft holds another answer than the one sent. */
    private ExamAttempt lateByFiveSeconds(Exam exam, UUID questionId, UUID drafted) throws Exception {
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, CLOCK.instant().minusSeconds(7205));
        attempt.touch(CLOCK.instant().minusSeconds(10));
        var draft = ExamAttemptDraft.empty(attempt.getId(), CLOCK.instant().minusSeconds(10));
        draft.replace(0, tools.jackson.databind.json.JsonMapper.builderWithJackson2Defaults().build()
                .writeValueAsString(List.of(new SubmittedAnswer(questionId, List.of(drafted)))),
                CLOCK.instant().minusSeconds(10));
        when(draftRepo.findById(attempt.getId())).thenReturn(Optional.of(draft));
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        return attempt;
    }

    @Test
    void scoresTheAnswersSentWithinTheHandInGraceDatedAtTheClocksEnd() throws Exception {
        Exam exam = publishedExam();
        UUID questionId = UUID.randomUUID(), correct = UUID.randomUUID(), wrong = UUID.randomUUID();
        ExamAttempt attempt = lateByFiveSeconds(exam, questionId, wrong);
        paperHolds(exam, attempt, List.of(graded(questionId, QuestionType.SINGLE_CHOICE, BigDecimal.ONE, null,
                List.of(new GradingOption(correct, true, null), new GradingOption(wrong, false, null)))));

        var result = scoring.submit(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(questionId, List.of(correct)))));

        assertThat(result.rawScore()).isEqualByComparingTo("1");
        assertThat(result.submittedAt()).isEqualTo(attempt.getExpiresAt());
    }

    @Test
    void neitherTheResultNorTheDeadlineWorkerScoresTheDraftWithinTheHandInGrace() throws Exception {
        Exam exam = publishedExam();
        ExamAttempt attempt = lateByFiveSeconds(exam, UUID.randomUUID(), UUID.randomUUID());

        scoring.finalizeExpired(attempt.getId());
        assertThatThrownBy(() -> scoring.result(attempt.getId())).isInstanceOf(ConflictException.class)
                .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("ATTEMPT_RESULT_NOT_READY");

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void resultReadFinalizesAnExpiredAttemptEvenWithoutBrowserSubmission() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1,
                CLOCK.instant().minusSeconds(7200).minus(ExamAttempt.HAND_IN_GRACE));
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(gradingQuery.load(exam.getId())).thenReturn(List.of());
        assertThat(scoring.result(attempt.getId()).status()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getSubmittedAt()).isEqualTo(attempt.getExpiresAt());
    }

    @Test
    void refusesAutosaveAtTheExactDeadline() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, CLOCK.instant().minusSeconds(7200));
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        assertThatThrownBy(() -> drafts.saveDraft(new SaveExamDraftCommand(attempt.getId(), 0, List.of())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("ATTEMPT_EXPIRED");
        verify(draftRepo, never()).saveAndFlush(any());
    }

    @Test
    void refusesTheWholeAttemptDraftOfAnAttemptWithAWindowBecauseItsSectionsAreSavedOneAtATime() {
        Exam exam = publishedWithWindow();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 2, exam.getMaxRawScore(), WINDOW,
                CLOCK.instant().minusSeconds(3600));
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));

        assertThatThrownBy(() -> drafts.saveDraft(new SaveExamDraftCommand(attempt.getId(), 0, List.of())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("DRAFT_SAVED_PER_SECTION");
        verify(draftRepo, never()).saveAndFlush(any());
        verify(gradingQuery, never()).load(any(ExamAttempt.class));
    }

    @Test
    void refusesTheWholeAttemptDraftOfASectionedPracticeToo() {
        Exam exam = publishedWithWindow();
        ExamAttempt practice = ExamAttempt.startSectionedPractice(exam, userId, Set.of(UUID.randomUUID()), 1,
                BigDecimal.TEN, 30, CLOCK.instant().minusSeconds(60));
        when(attemptRepo.findByIdForUpdate(practice.getId())).thenReturn(Optional.of(practice));

        assertThatThrownBy(() -> drafts.saveDraft(new SaveExamDraftCommand(practice.getId(), 0, List.of())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("DRAFT_SAVED_PER_SECTION");
        verify(draftRepo, never()).saveAndFlush(any());
    }

    @Test
    void staleAutosaveCannotReplaceTheOtherTabsAcceptedAnswers() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, CLOCK.instant());
        var draft = ExamAttemptDraft.empty(attempt.getId(), CLOCK.instant());
        draft.replace(0, "[]", CLOCK.instant());
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(gradingQuery.load(exam.getId())).thenReturn(List.of());
        when(draftRepo.findById(attempt.getId())).thenReturn(Optional.of(draft));
        assertThatThrownBy(() -> drafts.saveDraft(new SaveExamDraftCommand(attempt.getId(), 0, List.of())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("CONTENT_CHANGED");
        assertThat(draft.getRevision()).isEqualTo(1);
        verify(draftRepo, never()).saveAndFlush(any());
    }

    private static Exam publishedExam() {
        Exam exam = TestExams.lasting(7200,
                Exam.draft("TOEIC Practice Test", "Listening and reading", ExamType.MOCK, CertificateType.TOEIC,
                        CertificateVariant.LR, TargetLevel.B1, new BigDecimal("2.00"), null, UUID.randomUUID(),
                        Instant.now()));
        exam.publish(1, 2, new BigDecimal("2.00"), List.of(), 0, Instant.now());
        return exam;
    }

    /**
     * The real test is not picked up again once it was left: starting again ends the old sitting and begins a new one.
     */
    @Test
    void aFullSittingLeftForLongerThanTheGraceIsEndedAndNotResumed() {
        Exam exam = publishedExam();
        Instant left = CLOCK.instant().minusSeconds(600);
        ExamAttempt abandoned = ExamAttempt.start(exam, userId, 2, left);
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(examRepo.countQuestions(exam.getId())).thenReturn(2L);
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.of(abandoned));
        when(attemptRepo.findByIdForUpdate(abandoned.getId())).thenReturn(Optional.of(abandoned));
        when(gradingQuery.load(exam.getId())).thenReturn(List.of());

        ExamAttemptResult fresh = service.start(exam.getId());

        assertThat(fresh.id()).isNotEqualTo(abandoned.getId());
        assertThat(fresh.resumed()).isFalse();
        assertThat(abandoned.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        // Dated to when the learner was last there, not to this start.
        assertThat(abandoned.getSubmittedAt()).isEqualTo(left);
    }

    /** A reload is not leaving: the sitting is picked up where it was while the grace period lasts. */
    @Test
    void aFullSittingSeenWithinTheGraceIsResumedAsBefore() {
        Exam exam = publishedExam();
        ExamAttempt present = ExamAttempt.start(exam, userId, 2, CLOCK.instant().minusSeconds(600));
        present.touch(CLOCK.instant().minusSeconds(30));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.of(present));

        ExamAttemptResult result = service.start(exam.getId());

        assertThat(result.id()).isEqualTo(present.getId());
        assertThat(result.resumed()).isTrue();
        assertThat(present.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
    }

    @Test
    void aHeartbeatKeepsTheSittingOpen() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 2, CLOCK.instant().minusSeconds(100));
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));

        assertThat(drafts.heartbeat(attempt.getId())).isTrue();

        assertThat(attempt.lastSeen()).isEqualTo(CLOCK.instant());
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
    }

    /** A screen that was asleep past the grace period is told its sitting ended, rather than finding out on a save. */
    @Test
    void aHeartbeatAfterTheGraceFindsTheSittingEnded() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 2, CLOCK.instant().minusSeconds(900));
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(gradingQuery.load(exam.getId())).thenReturn(List.of());

        assertThat(drafts.heartbeat(attempt.getId())).isFalse();

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    /** A save must not revive a sitting that already ended: it would put off the worker that is about to end it. */
    @Test
    void aSaveFromAScreenThatCameBackAfterTheGraceIsRefused() {
        Exam exam = publishedExam();
        Instant left = CLOCK.instant().minusSeconds(900);
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, left);
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));

        assertThatThrownBy(() -> drafts.saveDraft(new SaveExamDraftCommand(attempt.getId(), 0, List.of())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("ATTEMPT_EXPIRED");

        verify(draftRepo, never()).saveAndFlush(any());
        assertThat(attempt.lastSeen()).isEqualTo(left);
    }

    @Test
    void aSubmitAfterTheGraceScoresWhatWasSavedBeforeLeaving() throws Exception {
        Exam exam = publishedExam();
        Instant left = CLOCK.instant().minusSeconds(900);
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, left);
        UUID questionId = UUID.randomUUID(), correct = UUID.randomUUID(), wrong = UUID.randomUUID();
        var question = graded(questionId, QuestionType.SINGLE_CHOICE, BigDecimal.ONE, null,
                List.of(new GradingOption(correct, true, null), new GradingOption(wrong, false, null)));
        var draft = ExamAttemptDraft.empty(attempt.getId(), left);
        draft.replace(0, tools.jackson.databind.json.JsonMapper.builderWithJackson2Defaults().build()
                .writeValueAsString(List.of(new SubmittedAnswer(questionId, List.of(correct)))), left);
        when(draftRepo.findById(attempt.getId())).thenReturn(Optional.of(draft));
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        paperHolds(exam, attempt, List.of(question));

        var result = scoring.submit(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(questionId, List.of(wrong)))));

        assertThat(result.rawScore()).isEqualByComparingTo("1");
        assertThat(result.submittedAt()).isEqualTo(left);
    }

    @Test
    void thePaperOfASittingLeftPastTheGraceIsNotHandedOutAgain() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, CLOCK.instant().minusSeconds(900));
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));

        assertThatThrownBy(() -> papers.paperForAttempt(attempt.getId())).isInstanceOf(ConflictException.class)
                .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("ATTEMPT_EXPIRED");
    }

    @Test
    void theWorkerEndsASittingNobodyHasBeenAtAndLeavesAPresentOneAlone() {
        Exam exam = publishedExam();
        ExamAttempt gone = ExamAttempt.start(exam, userId, 2, CLOCK.instant().minusSeconds(900));
        ExamAttempt here = ExamAttempt.start(exam, userId, 2, CLOCK.instant().minusSeconds(900));
        here.touch(CLOCK.instant().minusSeconds(10));
        when(attemptRepo.findByIdForUpdate(gone.getId())).thenReturn(Optional.of(gone));
        when(attemptRepo.findByIdForUpdate(here.getId())).thenReturn(Optional.of(here));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(gradingQuery.load(exam.getId())).thenReturn(List.of());

        scoring.finalizeAbandoned(gone.getId());
        scoring.finalizeAbandoned(here.getId());

        assertThat(gone.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(here.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
    }

    private static Exam publishedIelts(int questions) {
        Exam exam = TestExams.lasting(1800,
                Exam.draft("IELTS Academic Mock", "Listening", ExamType.MOCK, CertificateType.IELTS,
                        CertificateVariant.ACADEMIC, TargetLevel.B2, new BigDecimal(questions), null, UUID.randomUUID(),
                        Instant.now()));
        exam.publish(1, questions, new BigDecimal(questions), List.of(), 0, Instant.now());
        return exam;
    }

    private static GradingQuestion typed(UUID id, String... accepted) {
        return new GradingQuestion(id, QuestionType.TEXT_ENTRY, BigDecimal.ONE, null, List.of(), SECTION_ID,
                com.englow3.exam.entity.SectionType.LISTENING, java.util.Arrays.stream(accepted)
                        .map(text -> new ExamGradingQuery.GradingAcceptedAnswer(text, false)).toList(),
                null, null, null, null);
    }

    @SuppressWarnings("unchecked")
    @Test
    void storesWhatWasTypedOnATextQuestionAndGradesItAgainstTheAcceptedAnswers() {
        Exam exam = publishedIelts(1);
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, CLOCK.instant());
        UUID questionId = UUID.randomUUID();
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        paperHolds(exam, attempt, List.of(typed(questionId, "museum")));

        ExamAttemptResult result = scoring.submit(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(questionId, List.of(), "Museum"))));

        var stored = org.mockito.ArgumentCaptor.forClass(Iterable.class);
        verify(answerRepo).saveAll(stored.capture());
        assertThat((Iterable<com.englow3.exam.entity.AttemptAnswer>) stored.getValue()).singleElement()
                .satisfies(answer -> {
                    assertThat(answer.getTextAnswer()).isEqualTo("Museum");
                    assertThat(answer.isCorrect()).isTrue();
                });
        assertThat(result.questions()).singleElement().satisfies(review -> {
            assertThat(review.textAnswer()).isEqualTo("Museum");
            assertThat(review.acceptedAnswers()).containsExactly("museum");
        });
    }

    @Test
    void aWholeAttemptSubmitRefusesAWrittenAnswerInsteadOfFailingInTheAnswerKey() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, CLOCK.instant());
        GradingQuestion essay = new GradingQuestion(UUID.randomUUID(), QuestionType.WRITTEN_RESPONSE, BigDecimal.TEN,
                null, List.of(), SECTION_ID, SectionType.WRITING, List.of(), "Discuss", "Notes", 250,
                ResponseTaskType.TASK_2);
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        paperHolds(exam, attempt, List.of(essay));

        assertThatThrownBy(() -> scoring.submit(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(essay.id(), List.of(), "My essay")))))
                        .isInstanceOf(BadRequestException.class)
                        .extracting(error -> ((BadRequestException) error).getCode())
                        .isEqualTo("RESPONSE_NOT_ACCEPTED_HERE");
        verify(answerRepo, never()).saveAll(any());
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
    }

    @Test
    void refusesATypedAnswerToAChoiceQuestion() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, CLOCK.instant());
        UUID questionId = UUID.randomUUID();
        UUID option = UUID.randomUUID();
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        paperHolds(exam, attempt, List.of(graded(questionId, QuestionType.SINGLE_CHOICE, BigDecimal.ONE, null,
                List.of(new GradingOption(option, true, null), new GradingOption(UUID.randomUUID(), false, null)))));

        assertThatThrownBy(() -> scoring.submit(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(questionId, List.of(option), "B")))))
                        .isInstanceOf(BadRequestException.class)
                        .extracting(error -> ((BadRequestException) error).getCode())
                        .isEqualTo("TEXT_ANSWER_NOT_ACCEPTED");
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void refusesMoreChoicesThanAChooseTwoQuestionAllows() {
        Exam exam = publishedExam();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, CLOCK.instant());
        UUID questionId = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        paperHolds(exam, attempt,
                List.of(graded(questionId, QuestionType.MULTIPLE_CHOICE, new BigDecimal("2"), null,
                        List.of(new GradingOption(a, true, null), new GradingOption(b, true, null),
                                new GradingOption(c, false, null)))));

        assertThatThrownBy(() -> scoring.submit(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(questionId, List.of(a, b, c)))))).isInstanceOf(BadRequestException.class)
                        .extracting(error -> ((BadRequestException) error).getCode())
                        .isEqualTo("TOO_MANY_SELECTED_OPTIONS");
    }

    @SuppressWarnings("unchecked")
    @Test
    void recordsEachSectionWithTheBandFromTheCertificatesConversion() {
        Exam exam = publishedIelts(1);
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 1, CLOCK.instant());
        UUID questionId = UUID.randomUUID();
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        paperHolds(exam, attempt, List.of(typed(questionId, "museum")));
        when(conversionRepo.findByCertificateType(CertificateType.IELTS)).thenReturn(List.of(
                com.englow3.exam.entity.ScoreConversion.of(CertificateType.IELTS, null,
                        com.englow3.exam.entity.SectionType.LISTENING, 0, 0, new BigDecimal("0.0"),
                        java.time.LocalDate.parse("2026-01-01")),
                com.englow3.exam.entity.ScoreConversion.of(CertificateType.IELTS, null,
                        com.englow3.exam.entity.SectionType.LISTENING, 1, 1, new BigDecimal("9.0"),
                        java.time.LocalDate.parse("2026-01-01"))));

        ExamAttemptResult result = scoring.submit(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(questionId, List.of(), "museum"))));

        var saved = org.mockito.ArgumentCaptor.forClass(Iterable.class);
        verify(sectionResultRepo).saveAll(saved.capture());
        assertThat((Iterable<com.englow3.exam.entity.AttemptSectionResult>) saved.getValue()).singleElement()
                .satisfies(section -> {
                    assertThat(section.getSectionType()).isEqualTo(com.englow3.exam.entity.SectionType.LISTENING);
                    assertThat(section.getRawScore()).isEqualByComparingTo("1");
                    assertThat(section.getConvertedScore()).isEqualByComparingTo("9.0");
                });
        assertThat(result.sections()).singleElement()
                .satisfies(section -> assertThat(section.band()).isEqualByComparingTo("9.0"));
    }

    @Test
    void aPracticeIsNeverConvertedToABand() {
        Exam exam = publishedIelts(1);
        UUID partId = UUID.randomUUID();
        ExamAttempt attempt = ExamAttempt.startPractice(exam, userId, Set.of(partId), 1, BigDecimal.ONE, null,
                CLOCK.instant());
        UUID questionId = UUID.randomUUID();
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(gradingQuery.load(attempt)).thenReturn(List.of(typed(questionId, "museum")));

        ExamAttemptResult result = scoring.submit(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(questionId, List.of(), "museum"))));

        verify(conversionRepo, never()).findByCertificateType(any());
        assertThat(result.sections()).singleElement().satisfies(section -> assertThat(section.band()).isNull());
    }

    /** A published paper with a Writing or Speaking section, so the service starts it section by section. */
    private Exam publishedWithWindow() {
        Exam exam = TestExams.lasting(10_800,
                Exam.draft("IELTS Academic Mock", "Four skills", ExamType.MOCK, CertificateType.IELTS,
                        CertificateVariant.ACADEMIC, TargetLevel.B2, new BigDecimal("3"), null, UUID.randomUUID(),
                        Instant.now()));
        exam.publish(2, 3, new BigDecimal("3"), List.of(), 0, Instant.now());
        when(examRepo.countProductiveSections(exam.getId())).thenReturn(1L);
        return exam;
    }

    private static GradingQuestion inSection(SectionType sectionType) {
        return new GradingQuestion(UUID.randomUUID(), QuestionType.TEXT_ENTRY, BigDecimal.ONE, null, List.of(),
                UUID.randomUUID(), sectionType, List.of(), null, null, null, null);
    }

    private void noActiveAttemptOn(Exam exam) {
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.empty());
        when(examRepo.countQuestions(exam.getId())).thenReturn(3L);
    }

    @SuppressWarnings("unchecked")
    @Test
    void startingAPaperWithAWindowCreatesOneWaitingSectionPerSectionOfThePaper() {
        Exam exam = publishedWithWindow();
        noActiveAttemptOn(exam);
        when(gradingQuery.load(any(ExamAttempt.class))).thenReturn(List.of(inSection(SectionType.LISTENING),
                inSection(SectionType.LISTENING), inSection(SectionType.READING)));

        ExamAttemptResult result = service.start(exam.getId());

        var saved = org.mockito.ArgumentCaptor.forClass(Iterable.class);
        verify(sectionResultRepo).saveAll(saved.capture());
        List<AttemptSectionResult> sections = (List<AttemptSectionResult>) saved.getValue();
        assertThat(sections).extracting(AttemptSectionResult::getSectionType).containsExactly(SectionType.LISTENING,
                SectionType.READING);
        assertThat(sections).extracting(AttemptSectionResult::getStatus).containsOnly(AttemptSectionStatus.NOT_STARTED);
        assertThat(sections).extracting(AttemptSectionResult::getQuestionCount).containsExactly(2, 1);
        assertThat(sections.get(0).getMaxRawScore()).isEqualByComparingTo("2");
        assertThat(sections.get(1).getMaxRawScore()).isEqualByComparingTo("1");
        assertThat(sections).extracting(AttemptSectionResult::getExamAttemptId).containsOnly(result.id());
        assertThat(result.expiresAt()).isEqualTo(result.startedAt().plusSeconds(7 * 24 * 3600));
    }

    /** A sectioned attempt of the paper, started 8 days ago so its 7-day window is over. */
    private ExamAttempt expiredSectionedAttempt(Exam exam) {
        noActiveAttemptOn(exam);
        ExamAttempt expired = ExamAttempt.start(exam, userId, 3, exam.getMaxRawScore(), WINDOW,
                CLOCK.instant().minus(Duration.ofDays(8)));
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.of(expired));
        when(attemptRepo.findByIdForUpdate(expired.getId())).thenReturn(Optional.of(expired));
        return expired;
    }

    @Test
    void startingAgainAfterTheDeadlineHandsInTheOverdueSectionsBeforeClosingTheOldAttempt() {
        Exam exam = publishedWithWindow();
        ExamAttempt expired = expiredSectionedAttempt(exam);
        when(sectionResultRepo.findByExamAttemptId(expired.getId())).thenReturn(List.of());

        ExamAttemptResult result = service.start(exam.getId());

        var order = org.mockito.Mockito.inOrder(sweep, transactions);
        order.verify(sweep).sweep(expired.getId(), CLOCK.instant());
        order.verify(transactions).execute(any());
        assertThat(expired.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
        assertThat(result.id()).isNotEqualTo(expired.getId());
    }

    @Test
    void startingAgainIsRefusedWhileTheOldAttemptStillHasASectionToHandIn() {
        Exam exam = publishedWithWindow();
        ExamAttempt expired = expiredSectionedAttempt(exam);
        AttemptSectionResult listening = AttemptSectionResult.notStarted(expired.getId(), SectionType.LISTENING,
                BigDecimal.ONE, 1);
        expired.openSection(listening, 600, expired.getStartedAt());
        when(sectionResultRepo.findByExamAttemptId(expired.getId())).thenReturn(List.of(listening));
        org.mockito.Mockito.doThrow(new IllegalStateException("storage unavailable")).when(sweep).sweep(expired.getId(),
                CLOCK.instant());

        assertThatThrownBy(() -> service.start(exam.getId())).isInstanceOf(ConflictException.class)
                .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("ATTEMPT_STILL_CLOSING");

        assertThat(expired.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        verify(attemptRepo, never()).save(any());
    }

    @Test
    void startingWhileAnAttemptIsStillOnItsClockSweepsNothing() {
        Exam exam = publishedWithWindow();
        noActiveAttemptOn(exam);
        ExamAttempt open = ExamAttempt.start(exam, userId, 3, exam.getMaxRawScore(), WINDOW,
                CLOCK.instant().minusSeconds(60));
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.of(open));
        when(sectionResultRepo.findByExamAttemptId(open.getId())).thenReturn(List.of());

        assertThat(service.start(exam.getId()).id()).isEqualTo(open.getId());

        verifyNoInteractions(sweep);
    }

    @Test
    void startingAPaperWithoutAWindowCreatesNoSections() {
        Exam exam = publishedExam();
        noActiveAttemptOn(exam);

        service.start(exam.getId());

        verifyNoInteractions(sectionResultRepo, gradingQuery);
    }

    @Test
    void resumingAnAttemptWithAWindowShowsEachSectionWithItsStatusAndClock() {
        Exam exam = publishedWithWindow();
        ExamAttempt active = ExamAttempt.start(exam, userId, 3, exam.getMaxRawScore(), WINDOW, CLOCK.instant());
        AttemptSectionResult listening = AttemptSectionResult.notStarted(active.getId(), SectionType.LISTENING,
                BigDecimal.ONE, 1);
        AttemptSectionResult reading = AttemptSectionResult.notStarted(active.getId(), SectionType.READING,
                BigDecimal.ONE, 1);
        active.openSection(listening, 1800, CLOCK.instant());
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.of(active));
        when(sectionResultRepo.findByExamAttemptId(active.getId())).thenReturn(List.of(reading, listening));

        var result = service.activeAttempt(exam.getId(), com.englow3.exam.entity.ExamAttemptMode.FULL).orElseThrow();

        assertThat(result.sections())
                .extracting(ExamAttemptResult.SectionScore::sectionType, ExamAttemptResult.SectionScore::status,
                        ExamAttemptResult.SectionScore::startedAt, ExamAttemptResult.SectionScore::expiresAt)
                .containsExactly(
                        org.assertj.core.api.Assertions.tuple(SectionType.LISTENING, AttemptSectionStatus.IN_PROGRESS,
                                CLOCK.instant(), CLOCK.instant().plusSeconds(1800)),
                        org.assertj.core.api.Assertions.tuple(SectionType.READING, AttemptSectionStatus.NOT_STARTED,
                                null, null));
    }

    @Test
    void resumingASectionedPracticeShowsItsSectionsAndNamesItsParts() {
        Exam exam = publishedExam();
        UUID writing = UUID.randomUUID();
        ExamAttempt practice = ExamAttempt.startSectionedPractice(exam, userId, Set.of(writing), 1, BigDecimal.TEN,
                null, CLOCK.instant());
        AttemptSectionResult section = AttemptSectionResult.notStarted(practice.getId(), SectionType.WRITING,
                BigDecimal.TEN, 1);
        practice.openSection(section, 3600, CLOCK.instant());
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.PRACTICE, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.of(practice));
        when(sectionResultRepo.findByExamAttemptId(practice.getId())).thenReturn(List.of(section));
        when(outlineQuery.describe(List.of(writing)))
                .thenReturn(java.util.Map.of(writing, new ExamOutlineQuery.OutlinePart(writing, UUID.randomUUID(),
                        SectionType.WRITING, 3, 2, "Task 2", 0, BigDecimal.ZERO)));

        var result = service.activeAttempt(exam.getId(), com.englow3.exam.entity.ExamAttemptMode.PRACTICE)
                .orElseThrow();

        assertThat(result.mode()).isEqualTo(com.englow3.exam.entity.ExamAttemptMode.PRACTICE);
        assertThat(result.parts()).extracting(ExamAttemptResult.AttemptPart::title).containsExactly("Task 2");
        assertThat(result.sections())
                .extracting(ExamAttemptResult.SectionScore::sectionType, ExamAttemptResult.SectionScore::status,
                        ExamAttemptResult.SectionScore::band)
                .containsExactly(org.assertj.core.api.Assertions.tuple(SectionType.WRITING,
                        AttemptSectionStatus.IN_PROGRESS, null));
    }

    @Test
    void aSectionedPracticeIsNotSubmittedAsAWhole() {
        Exam exam = publishedExam();
        ExamAttempt practice = ExamAttempt.startSectionedPractice(exam, userId, Set.of(UUID.randomUUID()), 1,
                BigDecimal.TEN, null, CLOCK.instant());
        when(attemptRepo.findByIdForUpdate(practice.getId())).thenReturn(Optional.of(practice));

        assertThatThrownBy(() -> scoring.submit(new SubmitExamAttemptCommand(practice.getId(), List.of())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("ATTEMPT_SUBMITTED_PER_SECTION");
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void replacingAnOpenSectionedPracticeSetsItAsideFromItsSectionsAndStartsAnother() {
        Exam exam = publishedExam();
        ExamAttempt practice = ExamAttempt.startSectionedPractice(exam, userId, Set.of(UUID.randomUUID()), 1,
                BigDecimal.TEN, null, CLOCK.instant());
        AttemptSectionResult open = AttemptSectionResult.notStarted(practice.getId(), SectionType.WRITING,
                BigDecimal.TEN, 1);
        UUID writing = UUID.randomUUID();
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(outlineQuery.load(exam.getId())).thenReturn(List.of(outlinePart(writing, SectionType.WRITING)));
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.PRACTICE, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.of(practice));
        when(attemptRepo.findByIdForUpdate(practice.getId())).thenReturn(Optional.of(practice));
        when(sectionResultRepo.findByExamAttemptId(practice.getId())).thenReturn(List.of(open));
        when(attemptRepo.save(any(ExamAttempt.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(gradingQuery.load(any(ExamAttempt.class))).thenReturn(List.of(inSection(SectionType.WRITING)));

        var result = service.start(new com.englow3.exam.dto.command.StartExamAttemptCommand(exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.PRACTICE, Set.of(writing), null,
                com.englow3.exam.dto.command.StartExamAttemptCommand.OpenAttempt.REPLACE));

        assertThat(practice.getStatus()).isNotEqualTo(ExamAttemptStatus.IN_PROGRESS);
        assertThat(result.id()).isNotEqualTo(practice.getId());
        assertThat(result.resumed()).isFalse();
        // Set aside, not handed in: nothing of the old practice is stored as answers or scored.
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void anAttemptWithAWindowIsNotSubmittedAsAWhole() {
        Exam exam = publishedWithWindow();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 3, exam.getMaxRawScore(), WINDOW, CLOCK.instant());
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));

        assertThatThrownBy(() -> scoring.submit(new SubmitExamAttemptCommand(attempt.getId(), List.of())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("ATTEMPT_SUBMITTED_PER_SECTION");
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void anAttemptWithAWindowPastItsDeadlineIsNotScoredAsASingleSitting() {
        Exam exam = publishedWithWindow();
        ExamAttempt attempt = ExamAttempt.start(exam, userId, 3, exam.getMaxRawScore(), WINDOW,
                CLOCK.instant().minusSeconds(8 * 24 * 3600));
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));

        scoring.finalizeExpired(attempt.getId());
        assertThatThrownBy(() -> scoring.result(attempt.getId())).isInstanceOf(ConflictException.class)
                .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("ATTEMPT_RESULT_NOT_READY");

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        verify(answerRepo, never()).saveAll(any());
        verify(sectionResultRepo, never()).saveAll(any());
    }

    @Test
    void startingAgainSettlesAnExpiredAttemptWithAWindowFromItsSectionsInsteadOfScoringIt() {
        Exam exam = publishedWithWindow();
        ExamAttempt old = ExamAttempt.start(exam, userId, 3, exam.getMaxRawScore(), WINDOW,
                CLOCK.instant().minusSeconds(8 * 24 * 3600));
        AttemptSectionResult waiting = AttemptSectionResult.notStarted(old.getId(), SectionType.LISTENING,
                BigDecimal.ONE, 1);
        noActiveAttemptOn(exam);
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.of(old));
        when(attemptRepo.findByIdForUpdate(old.getId())).thenReturn(Optional.of(old));
        when(sectionResultRepo.findByExamAttemptId(old.getId())).thenReturn(List.of(waiting));
        when(gradingQuery.load(any(ExamAttempt.class))).thenReturn(List.of(inSection(SectionType.LISTENING)));

        var result = service.start(exam.getId());

        assertThat(old.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
        assertThat(result.id()).isNotEqualTo(old.getId());
        assertThat(result.resumed()).isFalse();
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void anOpenAttemptWithAWindowCannotBeReplaced() {
        Exam exam = publishedWithWindow();
        ExamAttempt active = ExamAttempt.start(exam, userId, 3, exam.getMaxRawScore(), WINDOW, CLOCK.instant());
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
        when(attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, ExamAttemptStatus.IN_PROGRESS))
                        .thenReturn(Optional.of(active));
        when(attemptRepo.findByIdForUpdate(active.getId())).thenReturn(Optional.of(active));

        assertThatThrownBy(() -> service.start(new com.englow3.exam.dto.command.StartExamAttemptCommand(exam.getId(),
                com.englow3.exam.entity.ExamAttemptMode.FULL, null, null,
                com.englow3.exam.dto.command.StartExamAttemptCommand.OpenAttempt.REPLACE)))
                        .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                        .isEqualTo("ATTEMPT_NOT_REPLACEABLE");
        assertThat(active.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        verify(attemptRepo, never()).save(any());
    }
}
