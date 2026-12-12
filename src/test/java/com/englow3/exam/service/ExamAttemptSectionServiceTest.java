package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.englow3.exam.api.ExamSittingScored;
import com.englow3.exam.dto.command.SaveExamDraftCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.dto.result.SectionSittingResult;
import com.englow3.exam.entity.AnswerGradingStatus;
import com.englow3.exam.entity.AttemptAnswer;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamAttemptDraft;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.ExamSection;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.ScoreConversion;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.entity.TargetLevel;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.query.ExamGradingQuery.GradingOption;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.repository.AttemptAnswerOptionRepository;
import com.englow3.exam.repository.AttemptAnswerRepository;
import com.englow3.exam.repository.AttemptSectionResultRepository;
import com.englow3.exam.repository.ExamAttemptDraftRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.repository.ExamSectionRepository;
import com.englow3.exam.repository.ScoreConversionRepository;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.PlacementRecorder;
import com.englow3.user.api.UserDirectory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ExamAttemptSectionServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-26T10:00:00Z"), ZoneOffset.UTC);
    private static final Instant NOW = CLOCK.instant();
    private static final int PAPER_SECONDS = 10_800;
    private static final int SECTION_SECONDS = 1800;

    private final ExamAttemptRepository attemptRepo = mock(ExamAttemptRepository.class);
    private final AttemptSectionResultRepository sectionResultRepo = mock(AttemptSectionResultRepository.class);
    private final ExamRepository examRepo = mock(ExamRepository.class);
    private final ExamSectionRepository examSectionRepo = mock(ExamSectionRepository.class);
    private final ScoreConversionRepository conversionRepo = mock(ScoreConversionRepository.class);
    private final ExamGradingQuery gradingQuery = mock(ExamGradingQuery.class);
    private final AttemptAnswerRepository answerRepo = mock(AttemptAnswerRepository.class);
    private final AttemptAnswerOptionRepository answerOptionRepo = mock(AttemptAnswerOptionRepository.class);
    private final ExamAttemptDraftRepository draftRepo = mock(ExamAttemptDraftRepository.class);
    private final UserDirectory userDirectory = mock(UserDirectory.class);
    private final ExamRecordingService recordingService = mock(ExamRecordingService.class);
    private final AnswerGrader answerGrader = mock(AnswerGrader.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final PlacementRecorder placementRecorder = mock(PlacementRecorder.class);
    private final TransactionTemplate transactions = mock(TransactionTemplate.class);
    private final JsonMapper mapper = JsonMapper.builderWithJackson2Defaults().build();
    private final ExamAttemptSettlementService settlement = new ExamAttemptSettlementService(attemptRepo, answerRepo,
            sectionResultRepo, examRepo, gradingQuery, answerGrader, events, placementRecorder, CLOCK);
    private final ExamSectionHandInService handIn = new ExamSectionHandInService(answerRepo, answerOptionRepo,
            conversionRepo, examRepo, answerGrader, settlement, mapper,
            new com.englow3.shared.time.StudyCalendar(CLOCK, "Asia/Ho_Chi_Minh"));
    private final ExamSectionSweepService sweeper = new ExamSectionSweepService(attemptRepo, sectionResultRepo,
            draftRepo, gradingQuery, recordingService, handIn, settlement, transactions, mapper, CLOCK);
    private final ExamAttemptSectionService service = new ExamAttemptSectionService(attemptRepo, sectionResultRepo,
            examRepo, examSectionRepo, gradingQuery, answerRepo, draftRepo, userDirectory, recordingService,
            answerGrader, handIn, settlement, transactions, mapper, CLOCK);

    private final UUID userId = UUID.randomUUID();
    private final UUID authorId = UUID.randomUUID();
    private Exam exam;
    private ExamAttempt attempt;
    /**
     * When the attempt under test was started; a test sets it before {@link #sitting} to put the deadline behind it.
     */
    private Instant startedAt = NOW;
    private final List<AttemptSectionResult> sections = new ArrayList<>();

    @SuppressWarnings("unchecked")
    @BeforeEach
    void identifyCaller() {
        when(userDirectory.requireCurrentUserId()).thenReturn(userId);
        when(answerGrader.current(any())).thenAnswer(invocation -> {
            java.util.Collection<UUID> asked = invocation.getArgument(0);
            return asked.stream().map(gradings::get).filter(java.util.Objects::nonNull).toList();
        });
        when(transactions.execute(any())).thenAnswer(invocation -> ((TransactionCallback<?>) invocation.getArgument(0))
                .doInTransaction(mock(TransactionStatus.class)));
        doAnswer(invocation -> {
            ((Consumer<TransactionStatus>) invocation.getArgument(0)).accept(mock(TransactionStatus.class));
            return null;
        }).when(transactions).executeWithoutResult(any());
    }

    /** The learner has started a paper with a one-week window and these sections are waiting. */
    private void sitting(ExamType examType, SectionType... sectionTypes) {
        sitting(examType, null, null, sectionTypes);
    }

    private void sitting(ExamType examType, CertificateType certificate, CertificateVariant variant,
            SectionType... sectionTypes) {
        exam = Exam.draft("Paper", "Sections", examType, certificate, variant, TargetLevel.B2, PAPER_SECONDS,
                new BigDecimal("10"), null, authorId, Instant.now());
        exam.allowSittingsOver(7 * 24 * 3600);
        attempt = ExamAttempt.start(exam, userId, 4, startedAt);
        register(sectionTypes);
    }

    /**
     * The learner has started a practice of parts in these sections, on a clock of its own of {@code limitSeconds} or
     * none. Its deadline is its own expiry, and it has rows only for the sections its parts belong to.
     */
    private void practice(ExamType examType, CertificateType certificate, Integer limitSeconds,
            SectionType... sectionTypes) {
        exam = Exam.draft("Paper", "Sections", examType, certificate,
                certificate == null ? null : CertificateVariant.ACADEMIC, TargetLevel.B2, PAPER_SECONDS,
                new BigDecimal("10"), null, authorId, Instant.now());
        attempt = ExamAttempt.startSectionedPractice(exam, userId, java.util.Set.of(UUID.randomUUID()), 4,
                new BigDecimal("20"), limitSeconds, startedAt);
        register(sectionTypes);
    }

    private void register(SectionType... sectionTypes) {
        for (SectionType sectionType : sectionTypes) {
            sections.add(AttemptSectionResult.notStarted(attempt.getId(), sectionType, new BigDecimal("2"), 2));
        }
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(sectionResultRepo.findByExamAttemptId(attempt.getId())).thenReturn(sections);
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
    }

    /** The questions the attempt works on were read for the practice itself, never for the whole paper. */
    private void assertQuestionsWereReadForThePractice() {
        var asked = ArgumentCaptor.forClass(ExamAttempt.class);
        verify(gradingQuery, org.mockito.Mockito.atLeastOnce()).load(asked.capture());
        assertThat(asked.getAllValues()).containsOnly(attempt);
        verify(gradingQuery, never()).load(any(UUID.class));
    }

    private AttemptSectionResult section(SectionType sectionType) {
        return sections.stream().filter(section -> section.getSectionType() == sectionType).findFirst().orElseThrow();
    }

    private static GradingQuestion choice(SectionType sectionType, UUID correct, UUID wrong) {
        return new GradingQuestion(UUID.randomUUID(), QuestionType.SINGLE_CHOICE, BigDecimal.ONE, null,
                List.of(new GradingOption(correct, true, null), new GradingOption(wrong, false, null)),
                UUID.randomUUID(), sectionType, List.of(), null, null, null, null);
    }

    private static GradingQuestion essay(String content, String rubricNotes, Integer minimumWords) {
        return new GradingQuestion(UUID.randomUUID(), QuestionType.WRITTEN_RESPONSE, BigDecimal.TEN, null, List.of(),
                UUID.randomUUID(), SectionType.WRITING, List.of(), content, rubricNotes, minimumWords,
                ResponseTaskType.TASK_2);
    }

    private static GradingQuestion task(ResponseTaskType taskType, String content) {
        return new GradingQuestion(UUID.randomUUID(), QuestionType.WRITTEN_RESPONSE, BigDecimal.TEN, null, List.of(),
                UUID.randomUUID(), SectionType.WRITING, List.of(), content, "Notes", 150, taskType);
    }

    private static GradingQuestion talk(String content) {
        return talk(content, ResponseTaskType.PART_1);
    }

    private static GradingQuestion talk(String content, ResponseTaskType taskType) {
        return new GradingQuestion(UUID.randomUUID(), QuestionType.SPOKEN_RESPONSE, BigDecimal.TEN, null, List.of(),
                UUID.randomUUID(), SectionType.SPEAKING, List.of(), content, "Fluency notes", null, taskType);
    }

    private SubmitExamAttemptCommand handIn(SubmittedAnswer... answers) {
        return new SubmitExamAttemptCommand(attempt.getId(), List.of(answers));
    }

    @SuppressWarnings("unchecked")
    private List<AttemptAnswer> storedAnswers() {
        var stored = ArgumentCaptor.forClass(Iterable.class);
        verify(answerRepo).saveAll(stored.capture());
        return (List<AttemptAnswer>) stored.getValue();
    }

    private List<AnswerGrader.Request> gradingRequests(int expected) {
        var requests = ArgumentCaptor.forClass(AnswerGrader.Request.class);
        verify(answerGrader, org.mockito.Mockito.times(expected)).request(requests.capture());
        return requests.getAllValues();
    }

    private static ConflictException conflictOf(Throwable thrown) {
        assertThat(thrown).isInstanceOf(ConflictException.class);
        return (ConflictException) thrown;
    }

    @Test
    void opensASectionOnTheClockItsPaperGivesIt() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        when(gradingQuery.load(attempt)).thenReturn(List.of());
        when(examSectionRepo.findFirstByExamIdAndSectionTypeOrderByOrderNo(exam.getId(), SectionType.LISTENING))
                .thenReturn(Optional.of(ExamSection.create(exam.getId(), SectionType.LISTENING, 1, BigDecimal.TEN,
                        false, SECTION_SECONDS)));

        SectionSittingResult result = service.openSection(attempt.getId(), SectionType.LISTENING);

        assertThat(section(SectionType.LISTENING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
        assertThat(section(SectionType.LISTENING).getStartedAt()).isEqualTo(NOW);
        assertThat(section(SectionType.LISTENING).getExpiresAt()).isEqualTo(NOW.plusSeconds(SECTION_SECONDS));
        assertThat(result.sections())
                .extracting(SectionSittingResult.SectionState::type, SectionSittingResult.SectionState::status)
                .containsExactly(
                        org.assertj.core.api.Assertions.tuple(SectionType.LISTENING, AttemptSectionStatus.IN_PROGRESS),
                        org.assertj.core.api.Assertions.tuple(SectionType.READING, AttemptSectionStatus.NOT_STARTED));
    }

    @Test
    void aSectionWithNoLimitOfItsOwnRunsOnThePapersDuration() {
        sitting(ExamType.MOCK, SectionType.READING);
        when(gradingQuery.load(attempt)).thenReturn(List.of());
        when(examSectionRepo.findFirstByExamIdAndSectionTypeOrderByOrderNo(exam.getId(), SectionType.READING))
                .thenReturn(Optional
                        .of(ExamSection.create(exam.getId(), SectionType.READING, 1, BigDecimal.TEN, false, null)));

        service.openSection(attempt.getId(), SectionType.READING);

        assertThat(section(SectionType.READING).getExpiresAt()).isEqualTo(NOW.plusSeconds(PAPER_SECONDS));
    }

    @Test
    void opensAWritingSectionLikeAnyOtherWhenTheAllowanceCoversItsAnswers() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        when(gradingQuery.load(attempt))
                .thenReturn(List.of(task(ResponseTaskType.TASK_1, "Chart"), task(ResponseTaskType.TASK_2, "Essay")));
        when(answerGrader.canAfford(userId, "WRITING", 2)).thenReturn(true);

        service.openSection(attempt.getId(), SectionType.WRITING);

        assertThat(section(SectionType.WRITING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
        assertThat(section(SectionType.WRITING).getExpiresAt()).isEqualTo(NOW.plusSeconds(PAPER_SECONDS));
    }

    @Test
    void refusesToOpenAWritingSectionWhenTheAllowanceCannotMarkItsAnswersAndChangesNothing() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        when(gradingQuery.load(attempt))
                .thenReturn(List.of(task(ResponseTaskType.TASK_1, "Chart"), task(ResponseTaskType.TASK_2, "Essay")));
        when(answerGrader.canAfford(userId, "WRITING", 2)).thenReturn(false);

        assertThatThrownBy(() -> service.openSection(attempt.getId(), SectionType.WRITING))
                .satisfies(thrown -> assertThat(conflictOf(thrown).getCode()).isEqualTo("GRADING_DAILY_LIMIT_REACHED"));

        assertThat(section(SectionType.WRITING).getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
        assertThat(section(SectionType.WRITING).getStartedAt()).isNull();
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void refusesToOpenASpeakingSectionTheSameWay() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        when(gradingQuery.load(attempt)).thenReturn(
                List.of(talk("P1", ResponseTaskType.PART_1), talk("P2", ResponseTaskType.PART_2), talk("P3")));
        when(answerGrader.canAfford(userId, "SPEAKING", 3)).thenReturn(false);

        assertThatThrownBy(() -> service.openSection(attempt.getId(), SectionType.SPEAKING))
                .satisfies(thrown -> assertThat(conflictOf(thrown).getCode()).isEqualTo("GRADING_DAILY_LIMIT_REACHED"));

        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
    }

    @Test
    void aPracticeIsAskedAboutOnlyTheQuestionsOfItsChosenParts() {
        practice(ExamType.MOCK, CertificateType.IELTS, null, SectionType.SPEAKING);
        // load(attempt) holds only the chosen parts of a practice; here one Speaking part of two questions.
        when(gradingQuery.load(attempt)).thenReturn(List.of(talk("P1"), talk("P1b")));
        when(answerGrader.canAfford(userId, "SPEAKING", 2)).thenReturn(false);

        assertThatThrownBy(() -> service.openSection(attempt.getId(), SectionType.SPEAKING))
                .satisfies(thrown -> assertThat(conflictOf(thrown).getCode()).isEqualTo("GRADING_DAILY_LIMIT_REACHED"));

        assertQuestionsWereReadForThePractice();
        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);

        when(answerGrader.canAfford(userId, "SPEAKING", 2)).thenReturn(true);

        service.openSection(attempt.getId(), SectionType.SPEAKING);

        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
    }

    @Test
    void listeningAndReadingSectionsNeverAskAboutTheAllowance() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        when(gradingQuery.load(attempt)).thenReturn(List.of());
        when(answerGrader.canAfford(any(), anyString(), anyInt())).thenReturn(false);

        service.openSection(attempt.getId(), SectionType.LISTENING);
        attempt.submitSection(section(SectionType.LISTENING), NOW);
        service.openSection(attempt.getId(), SectionType.READING);

        assertThat(section(SectionType.READING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
        verify(answerGrader, never()).canAfford(any(), anyString(), anyInt());
    }

    @Test
    void refusesASectionOutOfTurnBeforeAskingAboutTheAllowance() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING, SectionType.WRITING);

        assertThatThrownBy(() -> service.openSection(attempt.getId(), SectionType.WRITING))
                .satisfies(thrown -> assertThat(conflictOf(thrown).getCode()).isEqualTo("SECTION_OUT_OF_ORDER"));

        assertThat(section(SectionType.WRITING).getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
        verify(answerGrader, never()).canAfford(any(), anyString(), anyInt());
    }

    @Test
    void aSectionAlreadyOpenKeepsItsOwnRefusalWhateverTheAllowance() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        when(gradingQuery.load(attempt)).thenReturn(List.of(essay("Discuss", "Notes", 250)));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));
        when(answerGrader.canAfford(any(), anyString(), anyInt())).thenReturn(false);

        assertThatThrownBy(() -> service.openSection(attempt.getId(), SectionType.WRITING))
                .satisfies(thrown -> assertThat(conflictOf(thrown).getCode()).isEqualTo("SECTION_NOT_OPENABLE"));
    }

    @Test
    void refusesASectionTheAttemptDoesNotHave() {
        sitting(ExamType.MOCK, SectionType.LISTENING);

        assertThatThrownBy(() -> service.openSection(attempt.getId(), SectionType.SPEAKING))
                .isInstanceOf(NotFoundException.class).extracting(e -> ((NotFoundException) e).getCode())
                .isEqualTo("NOT_FOUND");
    }

    @Test
    void hidesAnAttemptOwnedByAnotherLearner() {
        sitting(ExamType.MOCK, SectionType.LISTENING);
        when(userDirectory.requireCurrentUserId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> service.openSection(attempt.getId(), SectionType.LISTENING))
                .isInstanceOf(NotFoundException.class).extracting(e -> ((NotFoundException) e).getCode())
                .isEqualTo("NOT_FOUND");
        assertThat(section(SectionType.LISTENING).getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
    }

    @SuppressWarnings("unchecked")
    @Test
    void submitsASectionGradesItsAnswersAndKeepsTheAttemptOpenForTheOthers() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        UUID rightA = UUID.randomUUID(), wrongA = UUID.randomUUID(), rightB = UUID.randomUUID(),
                wrongB = UUID.randomUUID();
        GradingQuestion first = choice(SectionType.LISTENING, rightA, wrongA);
        GradingQuestion second = choice(SectionType.LISTENING, rightB, wrongB);
        when(gradingQuery.load(attempt))
                .thenReturn(List.of(first, second, choice(SectionType.READING, UUID.randomUUID(), UUID.randomUUID())));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(60));

        SectionSittingResult result = service.submitSection(
                new SubmitExamAttemptCommand(attempt.getId(), List.of(new SubmittedAnswer(first.id(), List.of(rightA)),
                        new SubmittedAnswer(second.id(), List.of(wrongB)))),
                SectionType.LISTENING);

        AttemptSectionResult listening = section(SectionType.LISTENING);
        assertThat(listening.getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(listening.getSubmittedAt()).isEqualTo(NOW);
        assertThat(listening.getRawScore()).isEqualByComparingTo("1");
        assertThat(listening.getCorrectAnswerCount()).isEqualTo(1);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        assertThat(result.status()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        var stored = ArgumentCaptor.forClass(Iterable.class);
        verify(answerRepo).saveAll(stored.capture());
        assertThat((Iterable<AttemptAnswer>) stored.getValue()).extracting(AttemptAnswer::getExamAttemptId)
                .containsOnly(attempt.getId());
        assertThat((Iterable<AttemptAnswer>) stored.getValue()).extracting(AttemptAnswer::getQuestionId)
                .containsExactlyInAnyOrder(first.id(), second.id());
        verify(answerOptionRepo).saveAll(any());
    }

    @Test
    void scoresTheAttemptWhenTheLastRequiredSectionIsHandedIn() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion question = choice(SectionType.READING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(question));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(600));
        attempt.submitSection(section(SectionType.LISTENING), new BigDecimal("3"), 3, null, NOW.minusSeconds(300));
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, NOW.minusSeconds(200));

        SectionSittingResult result = service.submitSection(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(question.id(), List.of(right)))), SectionType.READING);

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getRawScore()).isEqualByComparingTo("4");
        assertThat(attempt.getCorrectAnswerCount()).isEqualTo(4);
        assertThat(attempt.getScoredAt()).isEqualTo(NOW);
        assertThat(result.status()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    @Test
    void refusesAnAnswerToAQuestionOfAnotherSectionAndStoresNothing() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion reading = choice(SectionType.READING, right, wrong);
        when(gradingQuery.load(attempt))
                .thenReturn(List.of(choice(SectionType.LISTENING, UUID.randomUUID(), UUID.randomUUID()), reading));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(60));

        assertThatThrownBy(() -> service.submitSection(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(reading.id(), List.of(right)))), SectionType.LISTENING))
                        .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                        .isEqualTo("QUESTION_NOT_IN_EXAM");
        assertThat(section(SectionType.LISTENING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
        verify(answerRepo, never()).saveAll(any());
    }

    private void assertNothingHandedInAgain() {
        verify(answerRepo, never()).saveAll(any());
        verify(answerOptionRepo, never()).saveAll(any());
        verify(answerGrader, never()).request(any());
        verifyNoInteractions(recordingService, events, placementRecorder);
        verify(attemptRepo, never()).findByIdForUpdate(any());
        verify(gradingQuery, never()).load(any(ExamAttempt.class));
    }

    @Test
    void submittingASectionAlreadyHandedInReturnsTheSittingAndChangesNothing() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.SPEAKING);
        GradingQuestion question = choice(SectionType.LISTENING, UUID.randomUUID(), UUID.randomUUID());
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(60));
        attempt.submitSection(section(SectionType.LISTENING), NOW.minusSeconds(30));

        SectionSittingResult result = service.submitSection(
                handIn(new SubmittedAnswer(question.id(), List.of(UUID.randomUUID()))), SectionType.LISTENING);

        assertThat(result.sections()).filteredOn(state -> state.type() == SectionType.LISTENING).singleElement()
                .satisfies(state -> assertThat(state.status()).isEqualTo(AttemptSectionStatus.SUBMITTED));
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        assertNothingHandedInAgain();
        verifyNoInteractions(transactions);
    }

    @Test
    void submittingASkippedSectionReturnsTheSittingToo() {
        sitting(ExamType.LEVEL_CHECK, SectionType.READING, SectionType.SPEAKING);
        attempt.skipSection(section(SectionType.SPEAKING), ExamType.LEVEL_CHECK, NOW);

        SectionSittingResult result = service.submitSection(handIn(), SectionType.SPEAKING);

        assertThat(result.sections()).filteredOn(state -> state.type() == SectionType.SPEAKING).singleElement()
                .satisfies(state -> assertThat(state.status()).isEqualTo(AttemptSectionStatus.SKIPPED));
        assertNothingHandedInAgain();
    }

    @Test
    void aRetryOfASpeakingHandInSealsNothingAgain() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        GradingQuestion part = talk("Part 1");
        attempt.openSection(section(SectionType.SPEAKING), SECTION_SECONDS, NOW.minusSeconds(60));
        attempt.submitSection(section(SectionType.SPEAKING), NOW.minusSeconds(30));

        service.submitSection(handIn(new SubmittedAnswer(part.id(), List.of(), null, part.id())), SectionType.SPEAKING);

        assertNothingHandedInAgain();
    }

    @Test
    void aRequestThatLosesTheRaceForTheLockReturnsTheSittingWithoutHandingInTwice() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        UUID right = UUID.randomUUID();
        GradingQuestion question = choice(SectionType.LISTENING, right, UUID.randomUUID());
        when(gradingQuery.load(attempt)).thenReturn(List.of(question));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(60));
        // The early read finds the section open; by the time this request has the lock another one has handed it in.
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        when(sectionResultRepo.findByExamAttemptId(attempt.getId())).thenAnswer(invocation -> {
            if (reads.incrementAndGet() == 2) {
                attempt.submitSection(section(SectionType.LISTENING), NOW.minusSeconds(1));
            }
            return sections;
        });

        SectionSittingResult result = service.submitSection(handIn(new SubmittedAnswer(question.id(), List.of(right))),
                SectionType.LISTENING);

        assertThat(result.sections()).filteredOn(state -> state.type() == SectionType.LISTENING).singleElement()
                .satisfies(state -> assertThat(state.status()).isEqualTo(AttemptSectionStatus.SUBMITTED));
        verify(answerRepo, never()).saveAll(any());
        verify(answerGrader, never()).request(any());
        verifyNoInteractions(events, placementRecorder);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
    }

    @Test
    void submittingASectionNobodyOpenedIsStillRefused() {
        sitting(ExamType.MOCK, SectionType.LISTENING);
        GradingQuestion question = choice(SectionType.LISTENING, UUID.randomUUID(), UUID.randomUUID());
        when(gradingQuery.load(attempt)).thenReturn(List.of(question));

        assertThatThrownBy(() -> service.submitSection(handIn(), SectionType.LISTENING))
                .satisfies(failure -> assertThat(conflictOf(failure).getCode()).isEqualTo("SECTION_NOT_OPEN"));
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void takesASubmitArrivingWithinTheGraceAfterTheClockAndDatesItAtTheClocksEnd() {
        sitting(ExamType.MOCK, SectionType.LISTENING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion question = choice(SectionType.LISTENING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(question));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(SECTION_SECONDS + 5));

        service.submitSection(handIn(new SubmittedAnswer(question.id(), List.of(right))), SectionType.LISTENING);

        AttemptSectionResult listening = section(SectionType.LISTENING);
        assertThat(listening.getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(listening.getSubmittedAt()).isEqualTo(NOW.minusSeconds(5));
        assertThat(listening.getCorrectAnswerCount()).isEqualTo(1);
        assertThat(storedAnswers()).singleElement().satisfies(answer -> assertThat(answer.isCorrect()).isTrue());
    }

    @Test
    void refusesASubmitOnceTheSectionsClockAndTheGraceHaveRunOutAndLeavesTheSectionToBeClosed() {
        sitting(ExamType.MOCK, SectionType.LISTENING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion question = choice(SectionType.LISTENING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(question));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS,
                NOW.minusSeconds(SECTION_SECONDS).minus(ExamAttempt.HAND_IN_GRACE));

        assertThat(
                conflictOf(
                        catchThrowable(() -> service.submitSection(
                                new SubmitExamAttemptCommand(attempt.getId(),
                                        List.of(new SubmittedAnswer(question.id(), List.of(right)))),
                                SectionType.LISTENING))).getCode()).isEqualTo("SECTION_TIME_UP");
        assertThat(section(SectionType.LISTENING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void handsInAnEssayAsksGradingToMarkItAndLeavesTheAttemptAwaitingGrades() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.WRITING);
        GradingQuestion task = essay("Discuss both views", "Band 7 needs a clear position", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(task));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(600));
        attempt.submitSection(section(SectionType.LISTENING), new BigDecimal("3"), 3, null, NOW.minusSeconds(300));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        SectionSittingResult result = service
                .submitSection(handIn(new SubmittedAnswer(task.id(), List.of(), "My essay")), SectionType.WRITING);

        AttemptAnswer stored = storedAnswers().get(0);
        assertThat(stored.getGradingStatus()).isEqualTo(AnswerGradingStatus.AWAITING_GRADE);
        assertThat(stored.getTextAnswer()).isEqualTo("My essay");
        assertThat(stored.getAwardedRawScore()).isNull();
        AnswerGrader.Request request = gradingRequests(1).get(0);
        assertThat(request.answerId()).isEqualTo(stored.getId());
        assertThat(request.submittedBy()).isEqualTo(userId);
        assertThat(request.promptAuthorId()).isEqualTo(authorId);
        assertThat(request.skill()).isEqualTo("WRITING");
        assertThat(request.answerText()).isEqualTo("My essay");
        assertThat(request.audioObjectKey()).isNull();
        JsonNode snapshot = JsonMapper.builderWithJackson2Defaults().build().readTree(request.promptSnapshot());
        assertThat(snapshot.propertyNames()).containsExactlyInAnyOrder("prompt", "taskType", "rubricNotes",
                "minimumWords");
        assertThat(snapshot.path("prompt").asString()).isEqualTo("Discuss both views");
        assertThat(snapshot.path("taskType").asString()).isEqualTo("TASK_2");
        assertThat(snapshot.path("rubricNotes").asString()).isEqualTo("Band 7 needs a clear position");
        assertThat(snapshot.path("minimumWords").asInt()).isEqualTo(250);
        AttemptSectionResult writing = section(SectionType.WRITING);
        assertThat(writing.getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(writing.getRawScore()).isNull();
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
        assertThat(result.status()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
        verifyNoInteractions(recordingService);
    }

    @Test
    void handingInIsNeverRefusedForTheAllowanceItLeavesTheChoiceToGrading() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion task = essay("Discuss both views", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(task));
        when(answerGrader.canAfford(any(), anyString(), anyInt())).thenReturn(false);
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(task.id(), List.of(), "My essay")), SectionType.WRITING);

        assertThat(section(SectionType.WRITING).getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        gradingRequests(1);
        verify(answerGrader, never()).canAfford(any(), anyString(), anyInt());
    }

    @Test
    void anEssayUnderTheMinimumWordsIsStillHandedInAndMarked() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion task = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(task));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(task.id(), List.of(), "Far too short")), SectionType.WRITING);

        assertThat(gradingRequests(1).get(0).answerText()).isEqualTo("Far too short");
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
    }

    @Test
    void aBlankEssayIsScoredZeroAtOnceAndNeverSentToGrading() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion task = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(task));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        SectionSittingResult result = service.submitSection(handIn(new SubmittedAnswer(task.id(), List.of(), "  \n ")),
                SectionType.WRITING);

        AttemptAnswer stored = storedAnswers().get(0);
        assertThat(stored.getGradingStatus()).isEqualTo(AnswerGradingStatus.GRADED);
        assertThat(stored.getTextAnswer()).isNull();
        assertThat(stored.getAwardedRawScore()).isEqualByComparingTo("0");
        verifyNoInteractions(answerGrader);
        assertThat(section(SectionType.WRITING).getRawScore()).isEqualByComparingTo("0");
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(result.status()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    @Test
    void anEssayQuestionLeftOutOfTheAnswersIsUnansweredAndTheOthersAreMarked() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion first = essay("Task 1", "Notes 1", 150), second = essay("Task 2", "Notes 2", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(first, second));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(second.id(), List.of(), "Only task two")),
                SectionType.WRITING);

        assertThat(storedAnswers()).extracting(AttemptAnswer::getQuestionId, AttemptAnswer::getGradingStatus)
                .containsExactlyInAnyOrder(
                        org.assertj.core.api.Assertions.tuple(first.id(), AnswerGradingStatus.GRADED),
                        org.assertj.core.api.Assertions.tuple(second.id(), AnswerGradingStatus.AWAITING_GRADE));
        assertThat(gradingRequests(1).get(0).promptSnapshot()).contains("Task 2");
        assertThat(section(SectionType.WRITING).getRawScore()).isNull();
    }

    @Test
    void sealsEachListedRecordingBeforeTheTransactionOpensAndSendsTheSealedKeyToGrading() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        GradingQuestion first = talk("Part 1"), second = talk("Part 2"), unlisted = talk("Part 3");
        when(gradingQuery.load(attempt)).thenReturn(List.of(first, second, unlisted));
        when(recordingService.sealRecording(attempt.getId(), first)).thenReturn("sealed/first.wav");
        when(recordingService.sealRecording(attempt.getId(), second)).thenReturn("sealed/second.wav");
        attempt.openSection(section(SectionType.SPEAKING), SECTION_SECONDS, NOW.minusSeconds(60));

        SectionSittingResult result = service.submitSection(
                handIn(new SubmittedAnswer(first.id(), List.of()), new SubmittedAnswer(second.id(), List.of())),
                SectionType.SPEAKING);

        var order = inOrder(recordingService, transactions);
        order.verify(recordingService).sealRecording(attempt.getId(), first);
        order.verify(recordingService).sealRecording(attempt.getId(), second);
        order.verify(transactions).execute(any());
        verify(recordingService, never()).sealRecording(attempt.getId(), unlisted);
        assertThat(storedAnswers())
                .extracting(AttemptAnswer::getQuestionId, AttemptAnswer::getAudioObjectKey,
                        AttemptAnswer::getGradingStatus)
                .containsExactlyInAnyOrder(
                        org.assertj.core.api.Assertions.tuple(first.id(), "sealed/first.wav",
                                AnswerGradingStatus.AWAITING_GRADE),
                        org.assertj.core.api.Assertions.tuple(second.id(), "sealed/second.wav",
                                AnswerGradingStatus.AWAITING_GRADE),
                        org.assertj.core.api.Assertions.tuple(unlisted.id(), null, AnswerGradingStatus.GRADED));
        assertThat(gradingRequests(2))
                .extracting(AnswerGrader.Request::skill, AnswerGrader.Request::audioObjectKey,
                        AnswerGrader.Request::answerText, AnswerGrader.Request::promptAuthorId)
                .containsExactlyInAnyOrder(
                        org.assertj.core.api.Assertions.tuple("SPEAKING", "sealed/first.wav", null, authorId),
                        org.assertj.core.api.Assertions.tuple("SPEAKING", "sealed/second.wav", null, authorId));
        assertThat(result.status()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
    }

    @Test
    void tellsGradingWhichPartASpokenAnswerIs() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        GradingQuestion part = talk("Describe a place", ResponseTaskType.PART_2);
        when(gradingQuery.load(attempt)).thenReturn(List.of(part));
        when(recordingService.sealRecording(attempt.getId(), part)).thenReturn("sealed/part.wav");
        attempt.openSection(section(SectionType.SPEAKING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(part.id(), List.of())), SectionType.SPEAKING);

        JsonNode snapshot = JsonMapper.builderWithJackson2Defaults().build()
                .readTree(gradingRequests(1).get(0).promptSnapshot());
        assertThat(snapshot.path("taskType").asString()).isEqualTo("PART_2");
    }

    @Test
    void aSpeakingSectionWithNoRecordingListedIsScoredZeroWithoutSealingAnything() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        when(gradingQuery.load(attempt)).thenReturn(List.of(talk("Part 1"), talk("Part 2")));
        attempt.openSection(section(SectionType.SPEAKING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(), SectionType.SPEAKING);

        verifyNoInteractions(recordingService, answerGrader);
        assertThat(storedAnswers()).extracting(AttemptAnswer::getGradingStatus)
                .containsOnly(AnswerGradingStatus.GRADED);
        assertThat(section(SectionType.SPEAKING).getRawScore()).isEqualByComparingTo("0");
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    @Test
    void neverSealsARecordingForASectionAlreadyHandedIn() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        GradingQuestion part = talk("Part 1");
        when(gradingQuery.load(attempt)).thenReturn(List.of(part));
        attempt.openSection(section(SectionType.SPEAKING), SECTION_SECONDS, NOW.minusSeconds(600));
        attempt.submitSection(section(SectionType.SPEAKING), NOW.minusSeconds(300));

        SectionSittingResult result = service.submitSection(handIn(new SubmittedAnswer(part.id(), List.of())),
                SectionType.SPEAKING);

        assertThat(result.sections()).singleElement()
                .satisfies(state -> assertThat(state.status()).isEqualTo(AttemptSectionStatus.SUBMITTED));
        verifyNoInteractions(recordingService, answerGrader);
        verify(transactions, never()).execute(any());
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void doesNotSealARecordingOfAnotherSection() {
        sitting(ExamType.MOCK, SectionType.SPEAKING, SectionType.WRITING);
        GradingQuestion elsewhere = talk("Part 1");
        GradingQuestion task = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(elsewhere, task));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        assertThatThrownBy(() -> service.submitSection(handIn(new SubmittedAnswer(elsewhere.id(), List.of())),
                SectionType.WRITING)).isInstanceOf(BadRequestException.class);

        verifyNoInteractions(recordingService, answerGrader);
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void aRecordingThatCannotBeSealedRefusesTheHandInAndStoresNothing() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        GradingQuestion part = talk("Part 1");
        when(gradingQuery.load(attempt)).thenReturn(List.of(part));
        when(recordingService.sealRecording(attempt.getId(), part))
                .thenThrow(new ConflictException("RECORDING_MISSING", "Upload your answer"));
        attempt.openSection(section(SectionType.SPEAKING), SECTION_SECONDS, NOW.minusSeconds(60));

        assertThat(conflictOf(catchThrowable(
                () -> service.submitSection(handIn(new SubmittedAnswer(part.id(), List.of())), SectionType.SPEAKING)))
                        .getCode()).isEqualTo("RECORDING_MISSING");

        verify(transactions, never()).execute(any());
        verify(answerRepo, never()).saveAll(any());
        verifyNoInteractions(answerGrader);
        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
    }

    @Test
    void aGradingRequestThatFailsFailsTheHandIn() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion task = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(task));
        doThrow(new BadRequestException("GRADING_REQUEST_INVALID", "Invalid")).when(answerGrader).request(any());
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        assertThatThrownBy(() -> service.submitSection(handIn(new SubmittedAnswer(task.id(), List.of(), "Essay")),
                SectionType.WRITING)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void sendsNothingToGradingForASectionThatIsNotOpen() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion task = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(task));

        assertThatThrownBy(() -> service.submitSection(handIn(new SubmittedAnswer(task.id(), List.of(), "Essay")),
                SectionType.WRITING)).isInstanceOf(ConflictException.class);

        verifyNoInteractions(answerGrader);
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void storesNoAnswerForASectionThatWasNeverOpened() {
        sitting(ExamType.MOCK, SectionType.LISTENING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion question = choice(SectionType.LISTENING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(question));

        assertThatThrownBy(() -> service.submitSection(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(question.id(), List.of(right)))), SectionType.LISTENING))
                        .isInstanceOf(ConflictException.class);
        verify(answerRepo, never()).saveAll(any());
        verify(answerOptionRepo, never()).saveAll(any());
    }

    @Test
    void skipsTheSpeakingSectionOfALevelCheckAndScoresTheAttemptOnTheRest() {
        sitting(ExamType.LEVEL_CHECK, SectionType.READING, SectionType.SPEAKING);
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, NOW.minusSeconds(300));
        attempt.submitSection(section(SectionType.READING), new BigDecimal("2"), 2, null, NOW.minusSeconds(60));

        SectionSittingResult result = service.skipSection(attempt.getId(), SectionType.SPEAKING);

        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.SKIPPED);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(result.status()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    @Test
    void skippingASectionLeavesTheAttemptOpenWhileAnotherIsStillToBeSat() {
        sitting(ExamType.LEVEL_CHECK, SectionType.READING, SectionType.SPEAKING);

        service.skipSection(attempt.getId(), SectionType.SPEAKING);

        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.SKIPPED);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
    }

    @Test
    void doesNotSkipASpeakingSectionOfAPaperThatRequiresIt() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);

        assertThatThrownBy(() -> service.skipSection(attempt.getId(), SectionType.SPEAKING))
                .isInstanceOf(ConflictException.class);
        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
    }

    /** The conversion of a two-point section: nothing right 2.0, one right 5.0, both 9.0. */
    private void ieltsConversions(SectionType sectionType) {
        LocalDate effective = LocalDate.of(2020, 1, 1);
        when(conversionRepo.findByCertificateType(CertificateType.IELTS)).thenReturn(List.of(
                ScoreConversion.of(CertificateType.IELTS, null, sectionType, 0, 0, new BigDecimal("2.0"), effective),
                ScoreConversion.of(CertificateType.IELTS, null, sectionType, 1, 1, new BigDecimal("5.0"), effective),
                ScoreConversion.of(CertificateType.IELTS, null, sectionType, 2, 2, new BigDecimal("9.0"), effective)));
    }

    @Test
    void aListeningSectionOfAnIeltsPaperGetsItsBandWhenHandedIn() {
        sitting(ExamType.MOCK, CertificateType.IELTS, CertificateVariant.ACADEMIC, SectionType.LISTENING,
                SectionType.READING);
        ieltsConversions(SectionType.LISTENING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion first = choice(SectionType.LISTENING, right, wrong);
        GradingQuestion second = choice(SectionType.LISTENING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(first, second));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(first.id(), List.of(right)),
                new SubmittedAnswer(second.id(), List.of(wrong))), SectionType.LISTENING);

        assertThat(section(SectionType.LISTENING).getRawScore()).isEqualByComparingTo("1");
        assertThat(section(SectionType.LISTENING).getConvertedScore()).isEqualByComparingTo("5.0");
    }

    @Test
    void aSectionWithNoConversionForItsScoreIsHandedInWithoutABand() {
        sitting(ExamType.MOCK, CertificateType.IELTS, CertificateVariant.ACADEMIC, SectionType.READING);
        when(conversionRepo.findByCertificateType(CertificateType.IELTS)).thenReturn(List.of());
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion question = choice(SectionType.READING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(question));
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(question.id(), List.of(right))), SectionType.READING);

        assertThat(section(SectionType.READING).getRawScore()).isEqualByComparingTo("1");
        assertThat(section(SectionType.READING).getConvertedScore()).isNull();
    }

    @Test
    void aWindowedPaperThatIsNotIeltsGetsNoBandsAndNeedsNoConversion() {
        sitting(ExamType.MOCK, CertificateType.TOEIC, CertificateVariant.LR, SectionType.LISTENING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion question = choice(SectionType.LISTENING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(question));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(question.id(), List.of(right))), SectionType.LISTENING);

        assertThat(section(SectionType.LISTENING).getConvertedScore()).isNull();
        assertThat(attempt.getConvertedScore()).isNull();
        verifyNoInteractions(conversionRepo);
    }

    @Test
    void aWritingSectionOfAnIeltsPaperHandedInBlankIsBandZero() {
        sitting(ExamType.MOCK, CertificateType.IELTS, CertificateVariant.ACADEMIC, SectionType.WRITING);
        when(gradingQuery.load(attempt))
                .thenReturn(List.of(task(ResponseTaskType.TASK_1, "Chart"), task(ResponseTaskType.TASK_2, "Essay")));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(), SectionType.WRITING);

        assertThat(section(SectionType.WRITING).getRawScore()).isEqualByComparingTo("0");
        assertThat(section(SectionType.WRITING).getConvertedScore()).isEqualByComparingTo("0");
        verifyNoInteractions(answerGrader);
    }

    private static final Instant GRADED_AT = NOW.minusSeconds(600);

    /** What grading holds for each answer, as {@code AnswerGrader.current} reports it. */
    private final Map<UUID, AnswerGrader.Grading> gradings = new HashMap<>();
    private final List<GradingQuestion> paper = new ArrayList<>();
    private final List<AttemptAnswer> answers = new ArrayList<>();

    /** The section's questions are handed in with an answer each, all awaiting marks. */
    private List<AttemptAnswer> handedIn(SectionType sectionType, GradingQuestion... questions) {
        return handedInAt(NOW.minusSeconds(3600), NOW, sectionType, questions);
    }

    private List<AttemptAnswer> handedInAt(Instant openedAt, Instant settledAt, SectionType sectionType,
            GradingQuestion... questions) {
        attempt.openSection(section(sectionType), SECTION_SECONDS, openedAt);
        attempt.submitSection(section(sectionType), openedAt.plusSeconds(1800));
        List<AttemptAnswer> handedIn = new ArrayList<>();
        for (GradingQuestion question : questions) {
            AttemptAnswer answer = sectionType == SectionType.SPEAKING
                    ? AttemptAnswer.spoken(attempt.getId(), question.id(), "sealed/" + question.id() + ".wav", NOW)
                    : AttemptAnswer.written(attempt.getId(), question.id(), "My answer", NOW);
            handedIn.add(answer);
            when(answerRepo.findExamAttemptIdById(answer.getId())).thenReturn(Optional.of(attempt.getId()));
        }
        paper.addAll(List.of(questions));
        answers.addAll(handedIn);
        when(gradingQuery.load(attempt)).thenReturn(paper);
        when(answerRepo.findByExamAttemptId(attempt.getId())).thenReturn(answers);
        attempt.settle(sections, settledAt);
        return handedIn;
    }

    private void graded(AttemptAnswer answer, String overall) {
        gradings.put(answer.getId(), new AnswerGrader.Grading(answer.getId(), 1, "COMPLETED", new BigDecimal(overall),
                "{}", null, GRADED_AT));
    }

    private void corrected(AttemptAnswer answer, String overall) {
        gradings.put(answer.getId(), new AnswerGrader.Grading(answer.getId(), 2, "COMPLETED", new BigDecimal(overall),
                "{}", null, GRADED_AT.plusSeconds(86_400)));
    }

    private void ieltsSitting(SectionType... sectionTypes) {
        sitting(ExamType.MOCK, CertificateType.IELTS, CertificateVariant.ACADEMIC, sectionTypes);
    }

    @Test
    void recordsTheMarksOfACompletedGradingOnItsAnswerAndKeepsTheSectionWaitingForTheRest() {
        ieltsSitting(SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "6.0");

        settlement.gradeAnswer(essays.get(0).getId());

        assertThat(essays.get(0).getAwardedRawScore()).isEqualByComparingTo("6.67");
        assertThat(essays.get(0).getGradedAt()).isEqualTo(GRADED_AT);
        assertThat(essays.get(1).isAwaitingGrade()).isTrue();
        assertThat(section(SectionType.WRITING).getRawScore()).isNull();
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
    }

    @Test
    void scoresTheSectionAndTheAttemptWhenTheLastAnswerIsMarked() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "6.0");
        settlement.gradeAnswer(essays.get(0).getId());
        graded(essays.get(1), "9.0");

        settlement.gradeAnswer(essays.get(1).getId());

        AttemptSectionResult writing = section(SectionType.WRITING);
        assertThat(writing.getRawScore()).isEqualByComparingTo("16.67");
        assertThat(writing.getMaxRawScore()).isEqualByComparingTo("2");
        assertThat(writing.getCorrectAnswerCount()).isZero();
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getRawScore()).isEqualByComparingTo("16.67");
        assertThat(attempt.getScoredAt()).isEqualTo(NOW);
    }

    @Test
    void anEventHeardTwiceChangesNothingTheSecondTime() {
        ieltsSitting(SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        essays.forEach(essay -> graded(essay, "7.0"));
        settlement.gradeAnswer(essays.get(0).getId());
        settlement.gradeAnswer(essays.get(1).getId());
        BigDecimal raw = section(SectionType.WRITING).getRawScore();
        BigDecimal band = section(SectionType.WRITING).getConvertedScore();

        settlement.gradeAnswer(essays.get(1).getId());

        assertThat(section(SectionType.WRITING).getRawScore()).isEqualByComparingTo(raw);
        assertThat(section(SectionType.WRITING).getConvertedScore()).isEqualByComparingTo(band);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getScoredAt()).isEqualTo(NOW);
    }

    @Test
    void anEventForAGradingThatIsNotCompletedChangesNothing() {
        ieltsSitting(SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));
        gradings.put(essays.get(0).getId(),
                new AnswerGrader.Grading(essays.get(0).getId(), 1, "NEEDS_REVIEW", null, null, null, null));

        settlement.gradeAnswer(essays.get(0).getId());

        assertThat(essays.get(0).isAwaitingGrade()).isTrue();
        assertThat(section(SectionType.WRITING).getRawScore()).isNull();
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
        verifyNoInteractions(gradingQuery);
    }

    @Test
    void anEventForAnAnswerThatIsNoAttemptsIsIgnored() {
        UUID elsewhere = UUID.randomUUID();
        when(answerRepo.findExamAttemptIdById(elsewhere)).thenReturn(Optional.empty());

        settlement.gradeAnswer(elsewhere);

        verifyNoInteractions(attemptRepo, answerGrader);
    }

    @Test
    void anEventForAnAttemptThatIsGoneIsIgnored() {
        UUID answerId = UUID.randomUUID(), attemptId = UUID.randomUUID();
        when(answerRepo.findExamAttemptIdById(answerId)).thenReturn(Optional.of(attemptId));
        when(attemptRepo.findByIdForUpdate(attemptId)).thenReturn(Optional.empty());

        settlement.gradeAnswer(answerId);

        verifyNoInteractions(answerGrader);
    }

    @Test
    void takesTheMarksUnderTheAttemptsLockBeforeReadingAnything() {
        ieltsSitting(SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "6.0");

        settlement.gradeAnswer(essays.get(0).getId());

        var order = inOrder(attemptRepo, answerRepo, answerGrader);
        order.verify(attemptRepo).findByIdForUpdate(attempt.getId());
        order.verify(answerRepo).findByExamAttemptId(attempt.getId());
        order.verify(answerGrader).current(any());
    }

    @Test
    void aCorrectionAfterTheAttemptIsScoredRecomputesTheSectionAndTheOverallBandAndKeepsTheScoredTime() {
        ieltsSitting(SectionType.LISTENING, SectionType.READING, SectionType.WRITING, SectionType.SPEAKING);
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(7200));
        attempt.submitSection(section(SectionType.LISTENING), new BigDecimal("2"), 2, new BigDecimal("7.0"),
                NOW.minusSeconds(7000));
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, NOW.minusSeconds(7200));
        attempt.submitSection(section(SectionType.READING), new BigDecimal("2"), 2, new BigDecimal("7.0"),
                NOW.minusSeconds(7000));
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        List<AttemptAnswer> parts = handedIn(SectionType.SPEAKING, talk("Part 1", ResponseTaskType.PART_1),
                talk("Part 2", ResponseTaskType.PART_2), talk("Part 3", ResponseTaskType.PART_3));
        essays.forEach(essay -> graded(essay, "6.0"));
        parts.forEach(part -> graded(part, "6.0"));
        essays.forEach(essay -> settlement.gradeAnswer(essay.getId()));
        parts.forEach(part -> settlement.gradeAnswer(part.getId()));
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getConvertedScore()).isEqualByComparingTo("6.5");

        corrected(essays.get(1), "9.0");
        settlement.gradeAnswer(essays.get(1).getId());

        assertThat(essays.get(1).getAwardedRawScore()).isEqualByComparingTo("10");
        assertThat(section(SectionType.WRITING).getConvertedScore()).isEqualByComparingTo("8.0");
        assertThat(attempt.getConvertedScore()).isEqualByComparingTo("7.0");
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getScoredAt()).isEqualTo(NOW);
    }

    private void bothConversions() {
        LocalDate effective = LocalDate.of(2020, 1, 1);
        List<ScoreConversion> rows = new ArrayList<>();
        for (SectionType type : List.of(SectionType.LISTENING, SectionType.READING)) {
            rows.add(ScoreConversion.of(CertificateType.IELTS, null, type, 1, 1, new BigDecimal("5.0"), effective));
            rows.add(ScoreConversion.of(CertificateType.IELTS, null, type, 2, 2, new BigDecimal("9.0"), effective));
        }
        when(conversionRepo.findByCertificateType(CertificateType.IELTS)).thenReturn(rows);
    }

    @Test
    void recordsTheProvisionalBandOnceWhenListeningAndReadingAreBandedAndNothingAfterIt() {
        ieltsSitting(SectionType.LISTENING, SectionType.READING, SectionType.WRITING, SectionType.SPEAKING);
        bothConversions();
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion listening = choice(SectionType.LISTENING, right, wrong);
        GradingQuestion listeningTwo = choice(SectionType.LISTENING, right, wrong);
        GradingQuestion reading = choice(SectionType.READING, right, wrong);
        GradingQuestion readingTwo = choice(SectionType.READING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(listening, listeningTwo, reading, readingTwo,
                task(ResponseTaskType.TASK_1, "Chart"), task(ResponseTaskType.TASK_2, "Essay")));
        for (SectionType type : List.of(SectionType.LISTENING, SectionType.READING, SectionType.WRITING)) {
            attempt.openSection(section(type), SECTION_SECONDS, NOW.minusSeconds(600));
        }

        service.submitSection(handIn(new SubmittedAnswer(listening.id(), List.of(right)),
                new SubmittedAnswer(listeningTwo.id(), List.of(wrong))), SectionType.LISTENING);
        verifyNoInteractions(placementRecorder);
        service.submitSection(handIn(new SubmittedAnswer(reading.id(), List.of(right)),
                new SubmittedAnswer(readingTwo.id(), List.of(right))), SectionType.READING);

        // 5.0 for Listening, 9.0 for Reading: the lower one
        verify(placementRecorder).recordIeltsBand(userId, attempt.getId(), "B1", new BigDecimal("5.0"),
                attempt.getStartedAt(), false);
        service.submitSection(handIn(), SectionType.WRITING);

        verify(placementRecorder, org.mockito.Mockito.times(1)).recordIeltsBand(any(), any(), any(), any(), any(),
                org.mockito.Mockito.anyBoolean());
    }

    /** Listening and Reading banded 7.0, Writing and Speaking marked 6.0: overall 6.5, B2. */
    private List<AttemptAnswer> scoredIeltsAttempt() {
        ieltsSitting(SectionType.LISTENING, SectionType.READING, SectionType.WRITING, SectionType.SPEAKING);
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(7200));
        attempt.submitSection(section(SectionType.LISTENING), new BigDecimal("2"), 2, new BigDecimal("7.0"),
                NOW.minusSeconds(7000));
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, NOW.minusSeconds(7200));
        attempt.submitSection(section(SectionType.READING), new BigDecimal("2"), 2, new BigDecimal("7.0"),
                NOW.minusSeconds(7000));
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        List<AttemptAnswer> parts = handedIn(SectionType.SPEAKING, talk("Part 1", ResponseTaskType.PART_1),
                talk("Part 2", ResponseTaskType.PART_2), talk("Part 3", ResponseTaskType.PART_3));
        essays.forEach(essay -> graded(essay, "6.0"));
        parts.forEach(part -> graded(part, "6.0"));
        essays.forEach(essay -> settlement.gradeAnswer(essay.getId()));
        parts.forEach(part -> settlement.gradeAnswer(part.getId()));
        return essays;
    }

    @Test
    void recordsTheOverallBandAsFinalWhenTheAttemptIsScored() {
        scoredIeltsAttempt();

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        verify(placementRecorder).recordIeltsBand(userId, attempt.getId(), "B2", new BigDecimal("6.5"),
                attempt.getStartedAt(), true);
        verify(placementRecorder, org.mockito.Mockito.times(1)).recordIeltsBand(any(), any(), any(), any(), any(),
                org.mockito.Mockito.anyBoolean());
    }

    @Test
    void recordsTheNewOverallBandWhenACorrectionChangesItAndNothingWhenItDoesNot() {
        List<AttemptAnswer> essays = scoredIeltsAttempt();
        org.mockito.Mockito.clearInvocations(placementRecorder);

        settlement.gradeAnswer(essays.get(1).getId());
        verifyNoInteractions(placementRecorder);
        corrected(essays.get(1), "9.0");
        settlement.gradeAnswer(essays.get(1).getId());

        verify(placementRecorder).recordIeltsBand(userId, attempt.getId(), "C1", new BigDecimal("7.0"),
                attempt.getStartedAt(), true);
        settlement.gradeAnswer(essays.get(1).getId());
        verify(placementRecorder, org.mockito.Mockito.times(1)).recordIeltsBand(any(), any(), any(), any(), any(),
                org.mockito.Mockito.anyBoolean());
    }

    @Test
    void recordsNoBandForAPracticeOfAnIeltsPaper() {
        practice(ExamType.MOCK, CertificateType.IELTS, null, SectionType.LISTENING, SectionType.READING,
                SectionType.WRITING, SectionType.SPEAKING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion question = choice(SectionType.LISTENING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(question));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(question.id(), List.of(right))), SectionType.LISTENING);

        verifyNoInteractions(placementRecorder);
    }

    @Test
    void recordsNoBandForAWindowedPaperThatIsNotIelts() {
        sitting(ExamType.MOCK, CertificateType.TOEIC, CertificateVariant.LR, SectionType.LISTENING, SectionType.READING,
                SectionType.WRITING, SectionType.SPEAKING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion listening = choice(SectionType.LISTENING, right, wrong);
        GradingQuestion reading = choice(SectionType.READING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(listening, reading));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(60));
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(listening.id(), List.of(right))), SectionType.LISTENING);
        service.submitSection(handIn(new SubmittedAnswer(reading.id(), List.of(right))), SectionType.READING);

        verifyNoInteractions(placementRecorder);
    }

    @Test
    void aStaleRevisionArrivingAfterACorrectionChangesNeitherTheAnswerNorTheSection() {
        ieltsSitting(SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "6.0");
        graded(essays.get(1), "6.0");
        essays.forEach(essay -> settlement.gradeAnswer(essay.getId()));
        corrected(essays.get(1), "9.0");
        settlement.gradeAnswer(essays.get(1).getId());
        BigDecimal band = section(SectionType.WRITING).getConvertedScore();
        graded(essays.get(1), "3.0");

        settlement.gradeAnswer(essays.get(1).getId());

        assertThat(essays.get(1).getAwardedRawScore()).isEqualByComparingTo("10");
        assertThat(section(SectionType.WRITING).getConvertedScore()).isEqualByComparingTo(band);
    }

    @Test
    void aMarkArrivingAfterTheAttemptExpiredIsRecordedButTheAttemptStaysExpired() {
        ieltsSitting(SectionType.WRITING, SectionType.SPEAKING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));
        attempt.settle(sections, NOW.plus(java.time.Duration.ofDays(15)));
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
        graded(essays.get(0), "6.0");

        settlement.gradeAnswer(essays.get(0).getId());

        assertThat(essays.get(0).getAwardedRawScore()).isEqualByComparingTo("6.67");
        assertThat(section(SectionType.WRITING).getRawScore()).isEqualByComparingTo("6.67");
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
        assertThat(attempt.getConvertedScore()).isNull();
    }

    @Test
    void theSweepTakesInTheMarksOfAnAnnouncementThatWasLost() {
        ieltsSitting(SectionType.WRITING, SectionType.SPEAKING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        List<AttemptAnswer> parts = handedIn(SectionType.SPEAKING, talk("Part 1", ResponseTaskType.PART_1));
        essays.forEach(essay -> graded(essay, "7.0"));
        parts.forEach(part -> graded(part, "7.0"));

        sweeper.sweep(attempt.getId());

        var asked = ArgumentCaptor.forClass(java.util.Collection.class);
        verify(answerGrader).current(asked.capture());
        assertThat(asked.getValue()).containsExactlyInAnyOrder(essays.get(0).getId(), essays.get(1).getId(),
                parts.get(0).getId());
        assertThat(section(SectionType.WRITING).getRawScore()).isNotNull();
        assertThat(section(SectionType.SPEAKING).getRawScore()).isNotNull();
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    @Test
    void theSweepAsksOnlyAboutAnswersStillAwaitingMarks() {
        ieltsSitting(SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "6.0");
        settlement.gradeAnswer(essays.get(0).getId());
        org.mockito.Mockito.clearInvocations(answerGrader);

        sweeper.sweep(attempt.getId());

        var asked = ArgumentCaptor.forClass(java.util.Collection.class);
        verify(answerGrader).current(asked.capture());
        assertThat(asked.getValue()).containsExactly(essays.get(1).getId());
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
    }

    @Test
    void sweepingAnAttemptThatIsGoneTakesInNoMarks() {
        UUID attemptId = UUID.randomUUID();
        when(attemptRepo.findByIdForUpdate(attemptId)).thenReturn(Optional.empty());

        sweeper.sweep(attemptId);

        verifyNoInteractions(answerGrader);
    }

    @Test
    void aFailingReadOfGradingLeavesTheAnswersAwaitingAndPropagates() {
        ieltsSitting(SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));
        doThrow(new IllegalStateException("grading unavailable")).when(answerGrader).current(any());

        assertThatThrownBy(() -> sweeper.sweep(attempt.getId())).isInstanceOf(IllegalStateException.class);

        assertThat(essays.get(0).isAwaitingGrade()).isTrue();
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
    }

    @Test
    void writingIsBandedWithTaskTwoCountingTwice() {
        ieltsSitting(SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "5.0");
        graded(essays.get(1), "7.0");

        sweeper.sweep(attempt.getId());

        assertThat(section(SectionType.WRITING).getConvertedScore()).isEqualByComparingTo("6.5");
    }

    @Test
    void writingIsBandedByTheTaskTypeNotByTheOrderOfTheQuestions() {
        ieltsSitting(SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"),
                task(ResponseTaskType.TASK_1, "Chart"));
        graded(essays.get(0), "7.0");
        graded(essays.get(1), "5.0");

        sweeper.sweep(attempt.getId());

        assertThat(section(SectionType.WRITING).getConvertedScore()).isEqualByComparingTo("6.5");
    }

    @Test
    void aTaskLeftUnansweredCountsAsBandZeroInWriting() {
        ieltsSitting(SectionType.WRITING);
        GradingQuestion first = task(ResponseTaskType.TASK_1, "Chart"), second = task(ResponseTaskType.TASK_2, "Essay");
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, second);
        AttemptAnswer unanswered = AttemptAnswer.graded(attempt.getId(), first.id(), false, BigDecimal.ZERO, NOW);
        answers.add(unanswered);
        paper.add(first);
        graded(essays.get(0), "6.0");

        sweeper.sweep(attempt.getId());

        assertThat(section(SectionType.WRITING).getConvertedScore()).isEqualByComparingTo("4.0");
    }

    @Test
    void aWritingSectionThatIsNotOneTaskOneAndOneTaskTwoHasNoBand() {
        ieltsSitting(SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "First essay"),
                task(ResponseTaskType.TASK_2, "Second essay"));
        essays.forEach(essay -> graded(essay, "7.0"));

        sweeper.sweep(attempt.getId());

        assertThat(section(SectionType.WRITING).getRawScore()).isNotNull();
        assertThat(section(SectionType.WRITING).getConvertedScore()).isNull();
    }

    @Test
    void speakingIsBandedByTheMeanOfItsParts() {
        ieltsSitting(SectionType.SPEAKING);
        List<AttemptAnswer> parts = handedIn(SectionType.SPEAKING, talk("Part 1", ResponseTaskType.PART_1),
                talk("Part 2", ResponseTaskType.PART_2), talk("Part 3", ResponseTaskType.PART_3));
        graded(parts.get(0), "6.0");
        graded(parts.get(1), "7.0");
        graded(parts.get(2), "7.5");

        sweeper.sweep(attempt.getId());

        assertThat(section(SectionType.SPEAKING).getConvertedScore()).isEqualByComparingTo("7.0");
    }

    @Test
    void theOverallBandIsTheIeltsMeanOfTheFourSectionBands() {
        ieltsSitting(SectionType.LISTENING, SectionType.READING, SectionType.WRITING, SectionType.SPEAKING);
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(7200));
        attempt.submitSection(section(SectionType.LISTENING), new BigDecimal("2"), 2, new BigDecimal("7.0"),
                NOW.minusSeconds(7000));
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, NOW.minusSeconds(7200));
        attempt.submitSection(section(SectionType.READING), new BigDecimal("2"), 2, new BigDecimal("6.5"),
                NOW.minusSeconds(7000));
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        List<AttemptAnswer> parts = handedIn(SectionType.SPEAKING, talk("Part 1", ResponseTaskType.PART_1));
        essays.forEach(essay -> graded(essay, "6.5"));
        parts.forEach(part -> graded(part, "7.0"));

        sweeper.sweep(attempt.getId());

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getConvertedScore()).isEqualByComparingTo("7.0");
    }

    @Test
    void aPaperThatIsNotIeltsKeepsItsPointsAndGetsNoBands() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        essays.forEach(essay -> graded(essay, "6.0"));

        sweeper.sweep(attempt.getId());

        assertThat(section(SectionType.WRITING).getRawScore()).isEqualByComparingTo("13.34");
        assertThat(section(SectionType.WRITING).getConvertedScore()).isNull();
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getConvertedScore()).isNull();
    }

    // ---- the sweep: what the server does when nobody is there ----

    /** The last draft the learner saved, as the server reads it back. */
    private void draftOf(SubmittedAnswer... saved) {
        ExamAttemptDraft draft = ExamAttemptDraft.empty(attempt.getId(), NOW);
        draft.replace(0, mapper.writeValueAsString(List.of(saved)), NOW);
        when(draftRepo.findById(attempt.getId())).thenReturn(Optional.of(draft));
    }

    /** Opens the section so that its clock ran out {@code secondsAgo} seconds before now. */
    private Instant openedAndOverdue(SectionType sectionType, int secondsAgo) {
        Instant openedAt = NOW.minusSeconds(SECTION_SECONDS + secondsAgo);
        attempt.openSection(section(sectionType), SECTION_SECONDS, openedAt);
        return section(sectionType).getExpiresAt();
    }

    @Test
    void sweepHandsInASectionWhoseClockRanOutFromTheLastDraftDatedAtTheEndOfItsClock() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion listening = choice(SectionType.LISTENING, right, wrong);
        GradingQuestion reading = choice(SectionType.READING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(listening, reading));
        Instant clockRanOutAt = openedAndOverdue(SectionType.LISTENING, 60);
        draftOf(new SubmittedAnswer(listening.id(), List.of(right)), new SubmittedAnswer(reading.id(), List.of(right)));

        sweeper.sweep(attempt.getId());

        AttemptSectionResult handedIn = section(SectionType.LISTENING);
        assertThat(handedIn.getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(handedIn.getSubmittedAt()).isEqualTo(clockRanOutAt).isBefore(NOW);
        assertThat(handedIn.getRawScore()).isEqualByComparingTo("1");
        assertThat(storedAnswers()).singleElement().satisfies(answer -> {
            assertThat(answer.getQuestionId()).isEqualTo(listening.id());
            assertThat(answer.getAnsweredAt()).isEqualTo(clockRanOutAt);
        });
        assertThat(section(SectionType.READING).getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        var order = inOrder(attemptRepo, answerRepo);
        order.verify(attemptRepo).findByIdForUpdate(attempt.getId());
        order.verify(answerRepo).saveAll(any());
        verify(userDirectory, never()).requireCurrentUserId();
    }

    @Test
    void sweepLeavesASectionWithinTheHandInGraceForTheLearnersLateHandIn() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion listening = choice(SectionType.LISTENING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(listening));
        openedAndOverdue(SectionType.LISTENING, 5);
        draftOf(new SubmittedAnswer(listening.id(), List.of(wrong)));

        sweeper.sweep(attempt.getId());

        assertThat(section(SectionType.LISTENING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
        verify(answerRepo, never()).saveAll(any());

        sweeper.sweep(attempt.getId(), NOW);

        assertThat(section(SectionType.LISTENING).getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(storedAnswers()).singleElement().satisfies(answer -> assertThat(answer.isCorrect()).isFalse());
    }

    @Test
    void sweepIsNeverRefusedForTheAllowanceEither() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion task = essay("Discuss both views", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(task));
        when(answerGrader.canAfford(any(), anyString(), anyInt())).thenReturn(false);
        openedAndOverdue(SectionType.WRITING, 60);
        draftOf(new SubmittedAnswer(task.id(), List.of(), "What I had typed"));

        sweeper.sweep(attempt.getId());

        assertThat(section(SectionType.WRITING).getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        gradingRequests(1);
        verify(answerGrader, never()).canAfford(any(), anyString(), anyInt());
    }

    @Test
    void sweepSendsTheDraftsEssayToGradingAsTheLearnersOwnHandInWould() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion task = essay("Discuss both views", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(task));
        Instant clockRanOutAt = openedAndOverdue(SectionType.WRITING, 60);
        draftOf(new SubmittedAnswer(task.id(), List.of(), "What I had typed"));

        sweeper.sweep(attempt.getId());

        AttemptAnswer stored = storedAnswers().get(0);
        assertThat(stored.getGradingStatus()).isEqualTo(AnswerGradingStatus.AWAITING_GRADE);
        assertThat(stored.getTextAnswer()).isEqualTo("What I had typed");
        assertThat(stored.getAnsweredAt()).isEqualTo(clockRanOutAt);
        AnswerGrader.Request request = gradingRequests(1).get(0);
        assertThat(request.answerId()).isEqualTo(stored.getId());
        assertThat(request.submittedBy()).isEqualTo(userId);
        assertThat(request.promptAuthorId()).isEqualTo(authorId);
        assertThat(request.answerText()).isEqualTo("What I had typed");
        assertThat(section(SectionType.WRITING).getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(section(SectionType.WRITING).getSubmittedAt()).isEqualTo(clockRanOutAt);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
    }

    @Test
    void sweepHandsInAnEmptyListeningSectionScoredZeroWhenThereIsNoDraft() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        when(gradingQuery.load(attempt))
                .thenReturn(List.of(choice(SectionType.LISTENING, UUID.randomUUID(), UUID.randomUUID())));
        openedAndOverdue(SectionType.LISTENING, 60);

        sweeper.sweep(attempt.getId());

        assertThat(section(SectionType.LISTENING).getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(section(SectionType.LISTENING).getRawScore()).isEqualByComparingTo("0");
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
    }

    @Test
    void sweepScoresAWritingSectionZeroAtOnceWhenThereIsNoDraftAndSendsNothingToGrading() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        when(gradingQuery.load(attempt))
                .thenReturn(List.of(task(ResponseTaskType.TASK_1, "Chart"), task(ResponseTaskType.TASK_2, "Essay")));
        openedAndOverdue(SectionType.WRITING, 60);

        sweeper.sweep(attempt.getId());

        assertThat(storedAnswers()).extracting(AttemptAnswer::getGradingStatus)
                .containsOnly(AnswerGradingStatus.GRADED);
        verify(answerGrader, never()).request(any());
        assertThat(section(SectionType.WRITING).getRawScore()).isEqualByComparingTo("0");
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    @Test
    void sweepLeavesASpokenQuestionUnansweredWhenItsRecordingIsNoLongerThereAndSealsTheOthersBeforeTheTransaction() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        GradingQuestion kept = talk("Part 1"), lost = talk("Part 2", ResponseTaskType.PART_2);
        when(gradingQuery.load(attempt)).thenReturn(List.of(kept, lost));
        when(recordingService.sealRecording(attempt.getId(), kept)).thenReturn("sealed/kept.wav");
        when(recordingService.sealRecording(attempt.getId(), lost))
                .thenThrow(new ConflictException("RECORDING_MISSING", "Upload your answer"));
        openedAndOverdue(SectionType.SPEAKING, 60);
        draftOf(new SubmittedAnswer(kept.id(), List.of()), new SubmittedAnswer(lost.id(), List.of()));

        sweeper.sweep(attempt.getId());

        var order = inOrder(recordingService, transactions);
        order.verify(recordingService).sealRecording(attempt.getId(), kept);
        order.verify(transactions).executeWithoutResult(any());
        assertThat(storedAnswers())
                .extracting(AttemptAnswer::getQuestionId, AttemptAnswer::getAudioObjectKey,
                        AttemptAnswer::getGradingStatus)
                .containsExactlyInAnyOrder(
                        org.assertj.core.api.Assertions.tuple(kept.id(), "sealed/kept.wav",
                                AnswerGradingStatus.AWAITING_GRADE),
                        org.assertj.core.api.Assertions.tuple(lost.id(), null, AnswerGradingStatus.GRADED));
        assertThat(gradingRequests(1)).extracting(AnswerGrader.Request::audioObjectKey)
                .containsExactly("sealed/kept.wav");
        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
    }

    @Test
    void sweepNeverSealsARecordingTheDraftDoesNotList() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        GradingQuestion unlisted = talk("Part 1");
        when(gradingQuery.load(attempt)).thenReturn(List.of(unlisted));
        openedAndOverdue(SectionType.SPEAKING, 60);

        sweeper.sweep(attempt.getId());

        verifyNoInteractions(recordingService);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    @Test
    void sweepFailsWithoutHandingInWhenStorageFailsSoTheNextSweepCanTryAgain() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        GradingQuestion part = talk("Part 1");
        when(gradingQuery.load(attempt)).thenReturn(List.of(part));
        when(recordingService.sealRecording(attempt.getId(), part))
                .thenThrow(new IllegalStateException("storage unavailable"));
        openedAndOverdue(SectionType.SPEAKING, 60);
        draftOf(new SubmittedAnswer(part.id(), List.of()));

        assertThatThrownBy(() -> sweeper.sweep(attempt.getId())).isInstanceOf(IllegalStateException.class);

        verify(transactions, never()).executeWithoutResult(any());
        verify(answerRepo, never()).saveAll(any());
        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
    }

    @Test
    void theLearnerStillCannotHandInAfterTheClockWhileTheSweepCan() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        GradingQuestion part = talk("Part 1");
        when(gradingQuery.load(attempt)).thenReturn(List.of(part));
        when(recordingService.sealRecording(attempt.getId(), part)).thenReturn("sealed/part.wav");
        openedAndOverdue(SectionType.SPEAKING, 60);
        draftOf(new SubmittedAnswer(part.id(), List.of()));

        assertThat(conflictOf(catchThrowable(
                () -> service.submitSection(handIn(new SubmittedAnswer(part.id(), List.of())), SectionType.SPEAKING)))
                        .getCode()).isEqualTo("SECTION_TIME_UP");
        verifyNoInteractions(recordingService);
        verify(answerRepo, never()).saveAll(any());
        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);

        sweeper.sweep(attempt.getId());

        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(gradingRequests(1)).extracting(AnswerGrader.Request::audioObjectKey)
                .containsExactly("sealed/part.wav");
    }

    @Test
    void sweepLeavesASectionStillOnItsClockAlone() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        sweeper.sweep(attempt.getId());

        verifyNoInteractions(gradingQuery);
        verify(answerRepo, never()).saveAll(any());
        assertThat(section(SectionType.WRITING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
    }

    @Test
    void sweepOfAnAttemptThatIsGoneChangesNothing() {
        UUID attemptId = UUID.randomUUID();

        sweeper.sweep(attemptId);

        verify(answerRepo, never()).saveAll(any());
        verify(answerGrader, never()).request(any());
    }

    @Test
    void sweepExpiresAnAttemptPastItsDeadlineWithASectionNeverOpenedAndKeepsWhatWasHandedIn() {
        startedAt = NOW.minus(java.time.Duration.ofDays(8));
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, startedAt.plusSeconds(60));
        attempt.submitSection(section(SectionType.LISTENING), new BigDecimal("2"), 2, null, startedAt.plusSeconds(600));

        sweeper.sweep(attempt.getId());

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
        assertThat(section(SectionType.LISTENING).getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(section(SectionType.LISTENING).getRawScore()).isEqualByComparingTo("2");
        assertThat(section(SectionType.READING).getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
    }

    @Test
    void sweepHandsInTheDraftOfASectionLeftOpenAtTheDeadlineBeforeExpiringTheAttempt() {
        startedAt = NOW.minus(java.time.Duration.ofDays(8));
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion listening = choice(SectionType.LISTENING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(listening));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, attempt.getDeadlineAt().minusSeconds(600));
        draftOf(new SubmittedAnswer(listening.id(), List.of(right)));

        sweeper.sweep(attempt.getId());

        assertThat(section(SectionType.LISTENING).getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(section(SectionType.LISTENING).getSubmittedAt()).isEqualTo(attempt.getDeadlineAt());
        assertThat(section(SectionType.LISTENING).getRawScore()).isEqualByComparingTo("1");
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
    }

    @Test
    void sweepScoresAnAttemptWhoseLastSectionWasStillOpenAtTheDeadline() {
        startedAt = NOW.minus(java.time.Duration.ofDays(8));
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion reading = choice(SectionType.READING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(reading));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, startedAt.plusSeconds(60));
        attempt.submitSection(section(SectionType.LISTENING), new BigDecimal("2"), 2, null, startedAt.plusSeconds(600));
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, attempt.getDeadlineAt().minusSeconds(600));
        draftOf(new SubmittedAnswer(reading.id(), List.of(right)));

        sweeper.sweep(attempt.getId());

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getRawScore()).isEqualByComparingTo("3");
    }

    @Test
    void sweepTakesInTheMarksOfAnAnnouncementThatWasLostThenScoresTheAttempt() {
        ieltsSitting(SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
        essays.forEach(essay -> graded(essay, "7.0"));

        sweeper.sweep(attempt.getId());

        var asked = ArgumentCaptor.forClass(java.util.Collection.class);
        verify(answerGrader).current(asked.capture());
        assertThat(asked.getValue()).containsExactlyInAnyOrder(essays.get(0).getId(), essays.get(1).getId());
        assertThat(section(SectionType.WRITING).getRawScore()).isNotNull();
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    @Test
    void sweepKeepsAnAttemptWaitingOnMarksAwaitingGradesWhileTheGradingWindowIsOpen() {
        ieltsSitting(SectionType.WRITING);
        handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));

        sweeper.sweep(attempt.getId());

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
    }

    @Test
    void sweepKeepsAnAttemptWaitingOnMarksAwaitingGradesPastTheExpectedGradingDate() {
        startedAt = NOW.minus(java.time.Duration.ofDays(15));
        ieltsSitting(SectionType.WRITING);
        List<AttemptAnswer> essays = handedInAt(startedAt.plusSeconds(60), startedAt.plusSeconds(3600),
                SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
        assertThat(NOW).isAfter(attempt.getDeadlineAt().plus(ExamAttempt.GRADING_WINDOW));

        sweeper.sweep(attempt.getId());

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
        assertThat(essays.get(0).isAwaitingGrade()).isTrue();
    }

    @Test
    void sweepScoresAnAttemptPastTheGradingWindowWhoseMarksGradingHadAllAlong() {
        startedAt = NOW.minus(java.time.Duration.ofDays(15));
        ieltsSitting(SectionType.WRITING);
        List<AttemptAnswer> essays = handedInAt(startedAt.plusSeconds(60), startedAt.plusSeconds(3600),
                SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "6.0");

        sweeper.sweep(attempt.getId());

        assertThat(essays.get(0).getAwardedRawScore()).isEqualByComparingTo("6.67");
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    @Test
    void sweepingAgainAfterAHandInSealsStoresAndAsksForNothingMore() {
        sitting(ExamType.MOCK, SectionType.SPEAKING, SectionType.LISTENING);
        GradingQuestion part = talk("Part 1");
        when(gradingQuery.load(attempt)).thenReturn(List.of(part));
        when(recordingService.sealRecording(attempt.getId(), part)).thenReturn("sealed/part.wav");
        openedAndOverdue(SectionType.SPEAKING, 60);
        draftOf(new SubmittedAnswer(part.id(), List.of()));

        sweeper.sweep(attempt.getId());
        Instant submittedAt = section(SectionType.SPEAKING).getSubmittedAt();
        sweeper.sweep(attempt.getId());

        verify(recordingService, org.mockito.Mockito.times(1)).sealRecording(attempt.getId(), part);
        verify(answerRepo, org.mockito.Mockito.times(1)).saveAll(any());
        gradingRequests(1);
        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(section(SectionType.SPEAKING).getSubmittedAt()).isEqualTo(submittedAt);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
    }

    @Test
    void sweepingAgainAfterAnExpiryChangesNothing() {
        startedAt = NOW.minus(java.time.Duration.ofDays(8));
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, startedAt.plusSeconds(60));
        attempt.submitSection(section(SectionType.LISTENING), new BigDecimal("2"), 2, null, startedAt.plusSeconds(600));

        sweeper.sweep(attempt.getId());
        Instant submittedAt = attempt.getSubmittedAt();
        sweeper.sweep(attempt.getId());

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
        assertThat(attempt.getSubmittedAt()).isEqualTo(submittedAt);
        assertThat(section(SectionType.READING).getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
        verify(answerRepo, never()).saveAll(any());
    }

    // ---- announcing a scoring: once, on the move to SCORED, as a single sitting's scoring is ----

    private void assertAnnouncedOnce() {
        verify(events).publishEvent((Object) new ExamSittingScored(attempt.getId(), userId, exam.getId(), true));
    }

    @Test
    void announcesTheScoringWhenTheLastSectionIsHandedInAndNotTheHandInsBeforeIt() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion listening = choice(SectionType.LISTENING, right, wrong);
        GradingQuestion reading = choice(SectionType.READING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(listening, reading));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(600));
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, NOW.minusSeconds(600));

        service.submitSection(handIn(new SubmittedAnswer(listening.id(), List.of(right))), SectionType.LISTENING);
        verifyNoInteractions(events, placementRecorder);
        service.submitSection(handIn(new SubmittedAnswer(reading.id(), List.of(right))), SectionType.READING);

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertAnnouncedOnce();
        verifyNoInteractions(placementRecorder);
    }

    @Test
    void announcesTheScoringOfALevelCheckWhoseSpeakingSectionIsSkipped() {
        sitting(ExamType.LEVEL_CHECK, SectionType.READING, SectionType.SPEAKING);
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, NOW.minusSeconds(300));
        attempt.submitSection(section(SectionType.READING), new BigDecimal("2"), 2, null, NOW.minusSeconds(60));

        service.skipSection(attempt.getId(), SectionType.SPEAKING);

        assertAnnouncedOnce();
    }

    @Test
    void announcesTheScoringWhenTheLastAnswerIsMarkedAndNotTheMarksBeforeIt() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "6.0");
        settlement.gradeAnswer(essays.get(0).getId());
        verifyNoInteractions(events, placementRecorder);
        graded(essays.get(1), "9.0");

        settlement.gradeAnswer(essays.get(1).getId());

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertAnnouncedOnce();
    }

    @Test
    void anEventHeardTwiceAnnouncesTheScoringOnce() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "7.0");

        settlement.gradeAnswer(essays.get(0).getId());
        settlement.gradeAnswer(essays.get(0).getId());

        assertAnnouncedOnce();
    }

    @Test
    void announcesTheScoringOfMarksTakenInByTheSweep() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "7.0");

        sweeper.sweep(attempt.getId());

        assertAnnouncedOnce();
    }

    @Test
    void sweepAnnouncesTheScoringOfAnAttemptWhoseLastSectionWasStillOpenAtTheDeadline() {
        startedAt = NOW.minus(java.time.Duration.ofDays(8));
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion reading = choice(SectionType.READING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(reading));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, startedAt.plusSeconds(60));
        attempt.submitSection(section(SectionType.LISTENING), new BigDecimal("2"), 2, null, startedAt.plusSeconds(600));
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, attempt.getDeadlineAt().minusSeconds(600));
        draftOf(new SubmittedAnswer(reading.id(), List.of(right)));

        sweeper.sweep(attempt.getId());

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertAnnouncedOnce();
    }

    /** The sweep takes in marks and settles, then settles again: the second settling must not announce again. */
    @Test
    void sweepAnnouncesTheScoringOnceWhenMarksTakenInAreTheLastThingMissing() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "7.0");

        sweeper.sweep(attempt.getId());

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertAnnouncedOnce();
    }

    @Test
    void sweepingAScoredAttemptAgainAnnouncesNothingMore() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "7.0");
        sweeper.sweep(attempt.getId());

        sweeper.sweep(attempt.getId());

        assertAnnouncedOnce();
    }

    @Test
    void aCorrectionAfterTheAttemptIsScoredIsNotAnnouncedAgain() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        essays.forEach(essay -> graded(essay, "6.0"));
        essays.forEach(essay -> settlement.gradeAnswer(essay.getId()));
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);

        corrected(essays.get(1), "9.0");
        settlement.gradeAnswer(essays.get(1).getId());

        assertThat(essays.get(1).getAwardedRawScore()).isEqualByComparingTo("10");
        assertThat(attempt.getRawScore()).isEqualByComparingTo("16.67");
        assertAnnouncedOnce();
    }

    @Test
    void anExpiredAttemptIsNotAnnounced() {
        startedAt = NOW.minus(java.time.Duration.ofDays(8));
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, startedAt.plusSeconds(60));
        attempt.submitSection(section(SectionType.LISTENING), new BigDecimal("2"), 2, null, startedAt.plusSeconds(600));

        sweeper.sweep(attempt.getId());

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
        verifyNoInteractions(events, placementRecorder);
    }

    @Test
    void aMarkArrivingAfterTheAttemptExpiredIsNotAnnounced() {
        sitting(ExamType.MOCK, SectionType.WRITING, SectionType.LISTENING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));
        attempt.settle(sections, NOW.plus(java.time.Duration.ofDays(15)));
        graded(essays.get(0), "6.0");

        settlement.gradeAnswer(essays.get(0).getId());

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
        verifyNoInteractions(events, placementRecorder);
    }

    @Test
    void recordsThePlacementLevelWhenAPlacementPaperIsScored() {
        sitting(ExamType.PLACEMENT, SectionType.READING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion question = choice(SectionType.READING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(question));
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(question.id(), List.of(right))), SectionType.READING);

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getScorePercentage()).isEqualByComparingTo("10");
        assertAnnouncedOnce();
        verify(placementRecorder).record(eq(userId), eq(attempt.getId()), eq(attempt.getScorePercentage()),
                eq(attempt.getStartedAt()));
    }

    @Test
    void recordsThePlacementLevelOnlyOnceWhenAPlacementPaperIsScoredByItsLastMark() {
        sitting(ExamType.PLACEMENT, SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "7.0");
        settlement.gradeAnswer(essays.get(0).getId());
        corrected(essays.get(0), "9.0");

        settlement.gradeAnswer(essays.get(0).getId());

        verify(placementRecorder).record(eq(userId), eq(attempt.getId()), any(), eq(attempt.getStartedAt()));
    }

    @Test
    void recordsNoPlacementLevelForAPaperThatIsNotAPlacementPaper() {
        sitting(ExamType.LEVEL_CHECK, SectionType.READING, SectionType.SPEAKING);
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, NOW.minusSeconds(300));
        attempt.submitSection(section(SectionType.READING), new BigDecimal("2"), 2, null, NOW.minusSeconds(60));

        service.skipSection(attempt.getId(), SectionType.SPEAKING);

        assertAnnouncedOnce();
        verifyNoInteractions(placementRecorder);
    }

    // ---- a practice of Writing or Speaking parts goes through the same sections, on its chosen parts only ----

    @Test
    void aPracticeHandsInItsWritingSectionAndSendsGradingOnlyTheChosenPartsQuestion() {
        practice(ExamType.MOCK, null, null, SectionType.WRITING);
        GradingQuestion chosen = task(ResponseTaskType.TASK_2, "Discuss both views");
        when(gradingQuery.load(attempt)).thenReturn(List.of(chosen));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        SectionSittingResult result = service
                .submitSection(handIn(new SubmittedAnswer(chosen.id(), List.of(), "My essay")), SectionType.WRITING);

        assertThat(storedAnswers()).singleElement().satisfies(answer -> {
            assertThat(answer.getQuestionId()).isEqualTo(chosen.id());
            assertThat(answer.getGradingStatus()).isEqualTo(AnswerGradingStatus.AWAITING_GRADE);
        });
        AnswerGrader.Request request = gradingRequests(1).get(0);
        assertThat(request.skill()).isEqualTo("WRITING");
        assertThat(request.promptSnapshot()).contains("Discuss both views").contains("TASK_2");
        assertThat(section(SectionType.WRITING).getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
        assertThat(result.status()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
        assertThat(result.sectioned()).isTrue();
        assertThat(result.sections()).extracting(SectionSittingResult.SectionState::type)
                .containsExactly(SectionType.WRITING);
        assertQuestionsWereReadForThePractice();
    }

    @Test
    void aQuestionOfAPartThePracticeDidNotChooseIsRefusedOnHandInAndNothingIsStoredOrSent() {
        practice(ExamType.MOCK, null, null, SectionType.WRITING);
        GradingQuestion chosen = task(ResponseTaskType.TASK_2, "Essay");
        GradingQuestion notChosen = task(ResponseTaskType.TASK_1, "Chart");
        when(gradingQuery.load(attempt)).thenReturn(List.of(chosen));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        assertThatThrownBy(() -> service.submitSection(handIn(new SubmittedAnswer(notChosen.id(), List.of(), "Chart")),
                SectionType.WRITING)).isInstanceOf(BadRequestException.class)
                        .extracting(e -> ((BadRequestException) e).getCode()).isEqualTo("QUESTION_NOT_IN_EXAM");

        verify(answerRepo, never()).saveAll(any());
        verifyNoInteractions(answerGrader);
        assertThat(section(SectionType.WRITING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
    }

    @Test
    void aSpokenQuestionOfAPartThePracticeDidNotChooseGetsNoRecordingSealed() {
        practice(ExamType.MOCK, null, null, SectionType.SPEAKING);
        GradingQuestion chosen = talk("Part 2", ResponseTaskType.PART_2);
        GradingQuestion notChosen = talk("Part 1");
        when(gradingQuery.load(attempt)).thenReturn(List.of(chosen));
        attempt.openSection(section(SectionType.SPEAKING), SECTION_SECONDS, NOW.minusSeconds(60));

        assertThatThrownBy(() -> service.submitSection(handIn(new SubmittedAnswer(notChosen.id(), List.of())),
                SectionType.SPEAKING)).isInstanceOf(BadRequestException.class);

        verifyNoInteractions(recordingService, answerGrader);
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void aPracticeStoresARowOnlyForTheChosenQuestionsAndLeavesAChosenOneUnansweredAtZero() {
        practice(ExamType.MOCK, null, null, SectionType.SPEAKING);
        GradingQuestion first = talk("Part 2", ResponseTaskType.PART_2),
                second = talk("Part 3", ResponseTaskType.PART_3);
        when(gradingQuery.load(attempt)).thenReturn(List.of(first, second));
        when(recordingService.sealRecording(attempt.getId(), first)).thenReturn("sealed/first.wav");
        attempt.openSection(section(SectionType.SPEAKING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(first.id(), List.of())), SectionType.SPEAKING);

        assertThat(storedAnswers()).extracting(AttemptAnswer::getQuestionId, AttemptAnswer::getGradingStatus)
                .containsExactlyInAnyOrder(
                        org.assertj.core.api.Assertions.tuple(first.id(), AnswerGradingStatus.AWAITING_GRADE),
                        org.assertj.core.api.Assertions.tuple(second.id(), AnswerGradingStatus.GRADED));
        assertThat(gradingRequests(1)).extracting(AnswerGrader.Request::audioObjectKey)
                .containsExactly("sealed/first.wav");
    }

    @Test
    void aTimedPracticeOpensASectionOnTheTimeItHasLeftNotOnTheSectionsFullLimit() {
        practice(ExamType.MOCK, null, 600, SectionType.WRITING);
        when(examSectionRepo.findFirstByExamIdAndSectionTypeOrderByOrderNo(exam.getId(), SectionType.WRITING))
                .thenReturn(Optional
                        .of(ExamSection.create(exam.getId(), SectionType.WRITING, 1, BigDecimal.TEN, true, 3600)));

        service.openSection(attempt.getId(), SectionType.WRITING);

        assertThat(section(SectionType.WRITING).getStartedAt()).isEqualTo(NOW);
        assertThat(section(SectionType.WRITING).getExpiresAt()).isEqualTo(NOW.plusSeconds(600));
    }

    @Test
    void marksTakenInScoreAPracticeWithoutABandAndAnnounceItAsNotFull() {
        practice(ExamType.MOCK, CertificateType.IELTS, null, SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_1, "Chart"),
                task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "6.0");
        graded(essays.get(1), "9.0");

        settlement.gradeAnswer(essays.get(0).getId());
        settlement.gradeAnswer(essays.get(1).getId());

        assertThat(essays).extracting(AttemptAnswer::getAwardedRawScore).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("6.67"), new BigDecimal("10.00"));
        AttemptSectionResult writing = section(SectionType.WRITING);
        assertThat(writing.getRawScore()).isEqualByComparingTo("16.67");
        assertThat(writing.getConvertedScore()).isNull();
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getRawScore()).isEqualByComparingTo("16.67");
        assertThat(attempt.getConvertedScore()).isNull();
        verify(events).publishEvent((Object) new ExamSittingScored(attempt.getId(), userId, exam.getId(), false));
        verifyNoInteractions(placementRecorder);
        assertQuestionsWereReadForThePractice();
    }

    @Test
    void aPracticeIsNeverRecordedAsAPlacementEvenOfAPlacementPaper() {
        practice(ExamType.PLACEMENT, null, null, SectionType.WRITING);
        List<AttemptAnswer> essays = handedIn(SectionType.WRITING, task(ResponseTaskType.TASK_2, "Essay"));
        graded(essays.get(0), "7.0");

        settlement.gradeAnswer(essays.get(0).getId());

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        verify(events).publishEvent((Object) new ExamSittingScored(attempt.getId(), userId, exam.getId(), false));
        verifyNoInteractions(placementRecorder);
    }

    @Test
    void aListeningSectionOfAPracticeIsScoredOnTheSpotWithoutABandEvenOfAnIeltsPaper() {
        practice(ExamType.MOCK, CertificateType.IELTS, null, SectionType.LISTENING, SectionType.WRITING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion question = choice(SectionType.LISTENING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(question, task(ResponseTaskType.TASK_2, "Essay")));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(question.id(), List.of(right))), SectionType.LISTENING);

        assertThat(section(SectionType.LISTENING).getRawScore()).isEqualByComparingTo("1");
        assertThat(section(SectionType.LISTENING).getConvertedScore()).isNull();
        verifyNoInteractions(conversionRepo);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
    }

    @Test
    void sweepHandsInTheDraftOfAPracticeSectionWhoseClockRanOutOnTheChosenPartsOnly() {
        // A practice's sections run on its own clock: this one ran out a minute ago.
        startedAt = NOW.minusSeconds(SECTION_SECONDS + 60);
        practice(ExamType.MOCK, null, SECTION_SECONDS, SectionType.WRITING);
        GradingQuestion chosen = essay("Discuss both views", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(chosen));
        Instant clockRanOutAt = openedAndOverdue(SectionType.WRITING, 60);
        draftOf(new SubmittedAnswer(chosen.id(), List.of(), "What I had typed"));

        sweeper.sweep(attempt.getId());

        assertThat(storedAnswers()).singleElement().satisfies(answer -> {
            assertThat(answer.getQuestionId()).isEqualTo(chosen.id());
            assertThat(answer.getTextAnswer()).isEqualTo("What I had typed");
            assertThat(answer.getAnsweredAt()).isEqualTo(clockRanOutAt);
        });
        assertThat(gradingRequests(1).get(0).answerText()).isEqualTo("What I had typed");
        assertThat(section(SectionType.WRITING).getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(section(SectionType.WRITING).getSubmittedAt()).isEqualTo(clockRanOutAt);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
        assertQuestionsWereReadForThePractice();
    }

    @Test
    void sweepIgnoresADraftAnswerToAQuestionOfAPartThePracticeDidNotChoose() {
        // A practice's sections run on its own clock: this one ran out a minute ago.
        startedAt = NOW.minusSeconds(SECTION_SECONDS + 60);
        practice(ExamType.MOCK, null, SECTION_SECONDS, SectionType.WRITING);
        GradingQuestion chosen = essay("Discuss", "Notes", 250);
        GradingQuestion notChosen = task(ResponseTaskType.TASK_1, "Chart");
        when(gradingQuery.load(attempt)).thenReturn(List.of(chosen));
        openedAndOverdue(SectionType.WRITING, 60);
        draftOf(new SubmittedAnswer(notChosen.id(), List.of(), "Not part of this practice"));

        sweeper.sweep(attempt.getId());

        assertThat(storedAnswers()).singleElement().satisfies(answer -> {
            assertThat(answer.getQuestionId()).isEqualTo(chosen.id());
            assertThat(answer.getGradingStatus()).isEqualTo(AnswerGradingStatus.GRADED);
        });
        verify(answerGrader, never()).request(any());
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    // ---- the sitting a learner reads, and per-section drafts ----

    private ExamSection paperSection(SectionType sectionType, int orderNo) {
        ExamSection paperSection = ExamSection.create(exam.getId(), sectionType, orderNo, BigDecimal.TEN, false,
                SECTION_SECONDS);
        return paperSection;
    }

    private static SubmittedAnswer typed(GradingQuestion question, String text) {
        return new SubmittedAnswer(question.id(), List.of(), text);
    }

    private static SubmittedAnswer picked(GradingQuestion question, UUID option) {
        return new SubmittedAnswer(question.id(), List.of(option));
    }

    private void openSection(SectionType sectionType) {
        attempt.openSection(section(sectionType), SECTION_SECONDS, NOW.minusSeconds(60));
    }

    private List<SubmittedAnswer> savedDraft(ExamAttemptDraft draft) {
        return mapper.readValue(draft.getAnswers(), new tools.jackson.core.type.TypeReference<>() {
        });
    }

    @Test
    void theSittingListsTheSectionsInPaperOrderWithTheirPapersSectionIds() {
        sitting(ExamType.MOCK, SectionType.SPEAKING, SectionType.LISTENING);
        ExamSection listening = paperSection(SectionType.LISTENING, 1),
                speaking = paperSection(SectionType.SPEAKING, 2);
        when(examSectionRepo.findByExamIdOrderByOrderNo(exam.getId())).thenReturn(List.of(listening, speaking));

        SectionSittingResult sitting = service.inspect(attempt.getId());

        assertThat(sitting.sections())
                .extracting(SectionSittingResult.SectionState::id, SectionSittingResult.SectionState::type)
                .containsExactly(org.assertj.core.api.Assertions.tuple(listening.getId(), SectionType.LISTENING),
                        org.assertj.core.api.Assertions.tuple(speaking.getId(), SectionType.SPEAKING));
        assertThat(sitting.attemptId()).isEqualTo(attempt.getId());
        assertThat(sitting.title()).isEqualTo("Paper");
        assertThat(sitting.sectioned()).isTrue();
        assertThat(sitting.deadlineAt()).isEqualTo(attempt.getDeadlineAt());
        assertThat(sitting.gradingDeadlineAt()).isEqualTo(attempt.getDeadlineAt().plus(ExamAttempt.GRADING_WINDOW));
        assertThat(sitting.draftVersion()).isZero();
        assertThat(sitting.draftAnswers()).isEmpty();
        assertThat(sitting.overallBand()).isNull();
        assertThat(sitting.estimated()).isTrue();
    }

    @Test
    void theSittingReadsThePapersSectionsOnceForTheirOrderAndTheirIds() {
        sitting(ExamType.MOCK, SectionType.SPEAKING, SectionType.LISTENING);
        when(examSectionRepo.findByExamIdOrderByOrderNo(exam.getId()))
                .thenReturn(List.of(paperSection(SectionType.LISTENING, 1), paperSection(SectionType.SPEAKING, 2)));

        service.inspect(attempt.getId());

        verify(examSectionRepo, times(1)).findByExamIdOrderByOrderNo(exam.getId());
    }

    @Test
    void readingTheSittingTakesNoLockAndChangesNothingEvenWhenASectionsClockRanOut() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        openedAndOverdue(SectionType.WRITING, 60);
        GradingQuestion essay = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(essay));
        draftOf(typed(essay, "Half an essay"));

        SectionSittingResult sitting = service.inspect(attempt.getId());

        // Still open as far as the read goes: handing in is the sweep's job.
        assertThat(sitting.sections()).singleElement()
                .satisfies(section -> assertThat(section.status()).isEqualTo(AttemptSectionStatus.IN_PROGRESS));
        assertThat(sitting.draftAnswers()).singleElement()
                .satisfies(answer -> assertThat(answer.textAnswer()).isEqualTo("Half an essay"));
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        verify(attemptRepo, never()).findByIdForUpdate(any());
        verify(attemptRepo, never()).save(any());
        verify(attemptRepo, never()).saveAndFlush(any());
        verify(sectionResultRepo, never()).save(any());
        verify(sectionResultRepo, never()).saveAll(any());
        verify(answerRepo, never()).save(any());
        verify(answerRepo, never()).saveAll(any());
        verify(draftRepo, never()).save(any());
        verify(draftRepo, never()).saveAndFlush(any());
        verify(answerGrader, never()).request(any());
        verifyNoInteractions(events, placementRecorder, recordingService, transactions);
    }

    @Test
    void theSittingShowsWhatWasHandedInWithGradingsReportAndAPlaybackLink() {
        ieltsSitting(SectionType.WRITING, SectionType.SPEAKING);
        GradingQuestion essay = essay("Discuss", "Notes", 250);
        List<AttemptAnswer> writing = handedIn(SectionType.WRITING, essay);
        List<AttemptAnswer> speaking = handedIn(SectionType.SPEAKING, talk("Part 1"));
        graded(writing.get(0), "6.5");
        gradings.put(writing.get(0).getId(), new AnswerGrader.Grading(writing.get(0).getId(), 1, "COMPLETED",
                new BigDecimal("6.5"), "{\"summary\":\"Good\"}", null, GRADED_AT));
        when(recordingService.playbackUrl("sealed/" + speaking.get(0).getQuestionId() + ".wav"))
                .thenReturn("https://storage.example/get");

        SectionSittingResult sitting = service.inspect(attempt.getId());

        assertThat(sitting.answers()).hasSize(2);
        SectionSittingResult.AnswerResult written = sitting.answers().stream()
                .filter(answer -> answer.questionId().equals(essay.id())).findFirst().orElseThrow();
        assertThat(written.report()).isEqualTo("{\"summary\":\"Good\"}");
        assertThat(written.textAnswer()).isEqualTo("My answer");
        assertThat(written.audioUrl()).isNull();
        assertThat(written.gradingStatus()).isEqualTo(AnswerGradingStatus.AWAITING_GRADE);
        SectionSittingResult.AnswerResult spoken = sitting.answers().stream()
                .filter(answer -> !answer.questionId().equals(essay.id())).findFirst().orElseThrow();
        assertThat(spoken.audioUrl()).isEqualTo("https://storage.example/get");
        assertThat(spoken.report()).isNull();
        // Nothing is stored in exam for a report: it is read from grading and never written back.
        verify(answerGrader, never()).request(any());
    }

    @Test
    void theOverallBandIsTheAttemptsConvertedScoreAndNoLongerEstimatedOnceItIsThere() {
        ieltsSitting(SectionType.WRITING);
        GradingQuestion essay = essay("Discuss", "Notes", 250);
        handedIn(SectionType.WRITING, essay);
        assertThat(service.inspect(attempt.getId()).estimated()).isTrue();

        attempt.score(BigDecimal.TEN, 0, NOW);
        attempt.recordConvertedScore(new BigDecimal("6.5"));
        SectionSittingResult scored = service.inspect(attempt.getId());

        assertThat(scored.overallBand()).isEqualByComparingTo("6.5");
        assertThat(scored.estimated()).isFalse();
    }

    @Test
    void anAnswerStillAwaitingMarksShowsZeroPoints() {
        ieltsSitting(SectionType.WRITING);
        handedIn(SectionType.WRITING, essay("Discuss", "Notes", 250));

        assertThat(service.inspect(attempt.getId()).answers()).singleElement()
                .satisfies(answer -> assertThat(answer.rawScore()).isEqualByComparingTo("0"));
    }

    @Test
    void hidesAnotherLearnersAttemptWhenReadingTheSitting() {
        sitting(ExamType.MOCK, SectionType.LISTENING);
        when(userDirectory.requireCurrentUserId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> service.inspect(attempt.getId())).isInstanceOf(NotFoundException.class)
                .extracting(e -> ((NotFoundException) e).getCode()).isEqualTo("NOT_FOUND");
    }

    @Test
    void savingASectionsDraftKeepsTheOtherSectionsAnswersAndReplacesItsOwn() {
        sitting(ExamType.MOCK, SectionType.WRITING, SectionType.LISTENING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion essay = essay("Discuss", "Notes", 250);
        GradingQuestion other = essay("Describe", "Notes", 150);
        GradingQuestion choice = choice(SectionType.LISTENING, right, wrong);
        when(gradingQuery.load(attempt)).thenReturn(List.of(essay, other, choice));
        openSection(SectionType.WRITING);
        draftOf(typed(essay, "Old"), picked(choice, right), typed(other, "Old other"));
        ExamAttemptDraft draft = draftRepo.findById(attempt.getId()).orElseThrow();

        SectionSittingResult sitting = service.saveDraft(
                new SaveExamDraftCommand(attempt.getId(), 1, List.of(typed(essay, "New text"))), SectionType.WRITING);

        assertThat(savedDraft(draft)).extracting(SubmittedAnswer::questionId, SubmittedAnswer::textAnswer)
                .containsExactlyInAnyOrder(org.assertj.core.api.Assertions.tuple(choice.id(), null),
                        org.assertj.core.api.Assertions.tuple(essay.id(), "New text"));
        assertThat(draft.getRevision()).isEqualTo(2);
        verify(draftRepo).saveAndFlush(draft);
        assertThat(sitting.draftVersion()).isEqualTo(2);
        assertThat(sitting.draftAnswers()).extracting(SubmittedAnswer::questionId)
                .containsExactlyInAnyOrder(choice.id(), essay.id());
        verify(attemptRepo).findByIdForUpdate(attempt.getId());
    }

    @Test
    void theFirstDraftOfAnAttemptIsCreatedFromRevisionZero() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion essay = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(essay));
        openSection(SectionType.WRITING);

        SectionSittingResult sitting = service.saveDraft(
                new SaveExamDraftCommand(attempt.getId(), 0, List.of(typed(essay, "Start"))), SectionType.WRITING);

        var saved = ArgumentCaptor.forClass(ExamAttemptDraft.class);
        verify(draftRepo).saveAndFlush(saved.capture());
        assertThat(savedDraft(saved.getValue())).extracting(SubmittedAnswer::textAnswer).containsExactly("Start");
        assertThat(saved.getValue().getRevision()).isEqualTo(1);
    }

    @Test
    void aDraftNamingAStaleRevisionIsRefusedAndStoresNothing() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion essay = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(essay));
        openSection(SectionType.WRITING);
        draftOf(typed(essay, "Mine"));
        ExamAttemptDraft draft = draftRepo.findById(attempt.getId()).orElseThrow();

        assertThatThrownBy(() -> service.saveDraft(
                new SaveExamDraftCommand(attempt.getId(), 0, List.of(typed(essay, "Other tab"))), SectionType.WRITING))
                        .satisfies(failure -> assertThat(conflictOf(failure).getCode()).isEqualTo("CONTENT_CHANGED"));
        assertThat(savedDraft(draft)).extracting(SubmittedAnswer::textAnswer).containsExactly("Mine");
        verify(draftRepo, never()).saveAndFlush(any());
    }

    @Test
    void aSectionNobodyOpenedTakesNoDraft() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion essay = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(essay));

        assertThatThrownBy(() -> service.saveDraft(
                new SaveExamDraftCommand(attempt.getId(), 0, List.of(typed(essay, "Early"))), SectionType.WRITING))
                        .satisfies(failure -> assertThat(conflictOf(failure).getCode()).isEqualTo("SECTION_NOT_OPEN"));
        verify(draftRepo, never()).saveAndFlush(any());
    }

    @Test
    void aSectionHandedInTakesNoDraft() {
        ieltsSitting(SectionType.WRITING);
        GradingQuestion essay = essay("Discuss", "Notes", 250);
        handedIn(SectionType.WRITING, essay);

        assertThatThrownBy(() -> service.saveDraft(
                new SaveExamDraftCommand(attempt.getId(), 0, List.of(typed(essay, "Late"))), SectionType.WRITING))
                        .satisfies(failure -> assertThat(conflictOf(failure).getCode()).isIn("SECTION_NOT_OPEN",
                                "ATTEMPT_NOT_OPEN"));
        verify(draftRepo, never()).saveAndFlush(any());
    }

    @Test
    void aSectionWhoseClockRanOutTakesNoDraftEvenBeforeTheSweepClosesIt() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion essay = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(attempt)).thenReturn(List.of(essay));
        openedAndOverdue(SectionType.WRITING, 1);
        draftOf(typed(essay, "Before the end"));
        ExamAttemptDraft draft = draftRepo.findById(attempt.getId()).orElseThrow();

        assertThatThrownBy(() -> service.saveDraft(
                new SaveExamDraftCommand(attempt.getId(), 1, List.of(typed(essay, "After the end"))),
                SectionType.WRITING))
                        .satisfies(failure -> assertThat(conflictOf(failure).getCode()).isEqualTo("SECTION_EXPIRED"));
        assertThat(savedDraft(draft)).extracting(SubmittedAnswer::textAnswer).containsExactly("Before the end");
    }

    @Test
    void aDraftOfOneSectionMayNotAnswerAQuestionOfAnother() {
        sitting(ExamType.MOCK, SectionType.WRITING, SectionType.LISTENING);
        GradingQuestion essay = essay("Discuss", "Notes", 250);
        GradingQuestion choice = choice(SectionType.LISTENING, UUID.randomUUID(), UUID.randomUUID());
        when(gradingQuery.load(attempt)).thenReturn(List.of(essay, choice));
        openSection(SectionType.WRITING);

        assertThatThrownBy(() -> service.saveDraft(
                new SaveExamDraftCommand(attempt.getId(), 0, List.of(picked(choice, UUID.randomUUID()))),
                SectionType.WRITING)).isInstanceOf(BadRequestException.class)
                        .extracting(e -> ((BadRequestException) e).getCode()).isEqualTo("QUESTION_NOT_IN_EXAM");
        verify(draftRepo, never()).saveAndFlush(any());
    }

    @Test
    void aPracticesDraftIsCheckedAgainstTheChosenPartsOnly() {
        practice(ExamType.MOCK, null, null, SectionType.WRITING);
        GradingQuestion chosen = essay("Discuss", "Notes", 250);
        GradingQuestion notChosen = task(ResponseTaskType.TASK_1, "Chart");
        when(gradingQuery.load(attempt)).thenReturn(List.of(chosen));
        openSection(SectionType.WRITING);

        assertThatThrownBy(() -> service.saveDraft(
                new SaveExamDraftCommand(attempt.getId(), 0, List.of(typed(notChosen, "Not mine"))),
                SectionType.WRITING)).isInstanceOf(BadRequestException.class)
                        .extracting(e -> ((BadRequestException) e).getCode()).isEqualTo("QUESTION_NOT_IN_EXAM");
        service.saveDraft(new SaveExamDraftCommand(attempt.getId(), 0, List.of(typed(chosen, "Mine"))),
                SectionType.WRITING);

        assertQuestionsWereReadForThePractice();
        verify(draftRepo).saveAndFlush(any());
    }

    @Test
    void aSpokenAnswerInADraftNamesItsOwnQuestionAsItsUpload() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        GradingQuestion part = talk("Part 1");
        when(gradingQuery.load(attempt)).thenReturn(List.of(part));
        openSection(SectionType.SPEAKING);

        service.saveDraft(new SaveExamDraftCommand(attempt.getId(), 0,
                List.of(new SubmittedAnswer(part.id(), List.of(), null, part.id()))), SectionType.SPEAKING);

        var saved = ArgumentCaptor.forClass(ExamAttemptDraft.class);
        verify(draftRepo).saveAndFlush(saved.capture());
        assertThat(savedDraft(saved.getValue())).singleElement()
                .satisfies(answer -> assertThat(answer.audioUploadId()).isEqualTo(part.id()));
        assertThatThrownBy(() -> service.saveDraft(
                new SaveExamDraftCommand(attempt.getId(), 0,
                        List.of(new SubmittedAnswer(part.id(), List.of(), null, UUID.randomUUID()))),
                SectionType.SPEAKING)).isInstanceOf(BadRequestException.class)
                        .extracting(e -> ((BadRequestException) e).getCode()).isEqualTo("AUDIO_UPLOAD_INVALID");
    }

    @Test
    void aSectionTheAttemptDoesNotHaveTakesNoDraft() {
        sitting(ExamType.MOCK, SectionType.LISTENING);

        assertThatThrownBy(
                () -> service.saveDraft(new SaveExamDraftCommand(attempt.getId(), 0, List.of()), SectionType.SPEAKING))
                        .isInstanceOf(NotFoundException.class).extracting(e -> ((NotFoundException) e).getCode())
                        .isEqualTo("NOT_FOUND");
    }

    @Test
    void hidesAnotherLearnersAttemptWhenSavingADraft() {
        sitting(ExamType.MOCK, SectionType.LISTENING);
        when(userDirectory.requireCurrentUserId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(
                () -> service.saveDraft(new SaveExamDraftCommand(attempt.getId(), 0, List.of()), SectionType.LISTENING))
                        .isInstanceOf(NotFoundException.class).extracting(e -> ((NotFoundException) e).getCode())
                        .isEqualTo("NOT_FOUND");
    }

    @Test
    void handingInASpokenAnswerAcceptsItsOwnQuestionIdAsTheUploadAndSealsOnce() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        GradingQuestion part = talk("Part 1");
        when(gradingQuery.load(attempt)).thenReturn(List.of(part));
        when(recordingService.sealRecording(attempt.getId(), part)).thenReturn("sealed/part.wav");
        openSection(SectionType.SPEAKING);

        SectionSittingResult sitting = service.submitSection(
                handIn(new SubmittedAnswer(part.id(), List.of(), null, part.id())), SectionType.SPEAKING);

        assertThat(storedAnswers()).singleElement()
                .satisfies(answer -> assertThat(answer.getAudioObjectKey()).isEqualTo("sealed/part.wav"));
        assertThat(sitting.status()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
    }

    @Test
    void handingInAnUploadIdThatIsNotTheQuestionsIsRefusedBeforeAnythingIsSealedOrStored() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        GradingQuestion part = talk("Part 1");
        when(gradingQuery.load(attempt)).thenReturn(List.of(part));
        openSection(SectionType.SPEAKING);

        assertThatThrownBy(() -> service.submitSection(
                handIn(new SubmittedAnswer(part.id(), List.of(), null, UUID.randomUUID())), SectionType.SPEAKING))
                        .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                        .isEqualTo("AUDIO_UPLOAD_INVALID");
        verify(answerRepo, never()).saveAll(any());
        verifyNoInteractions(answerGrader);
        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
    }

    @Test
    void theSittingAnswersOpenAndSkipToo() {
        sitting(ExamType.LEVEL_CHECK, SectionType.READING, SectionType.SPEAKING);
        when(examSectionRepo.findFirstByExamIdAndSectionTypeOrderByOrderNo(exam.getId(), SectionType.READING))
                .thenReturn(Optional.empty());

        SectionSittingResult opened = service.openSection(attempt.getId(), SectionType.READING);
        SectionSittingResult skipped = service.skipSection(attempt.getId(), SectionType.SPEAKING);

        assertThat(opened.sections()).extracting(SectionSittingResult.SectionState::status)
                .containsExactly(AttemptSectionStatus.IN_PROGRESS, AttemptSectionStatus.NOT_STARTED);
        assertThat(skipped.sections()).extracting(SectionSittingResult.SectionState::status)
                .containsExactly(AttemptSectionStatus.IN_PROGRESS, AttemptSectionStatus.SKIPPED);
    }

    private static Throwable catchThrowable(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        return org.assertj.core.api.Assertions.catchThrowable(call);
    }
}
