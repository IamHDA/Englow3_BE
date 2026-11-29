package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.dto.result.ExamAttemptResult;
import com.englow3.exam.entity.AnswerGradingStatus;
import com.englow3.exam.entity.AttemptAnswer;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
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
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.repository.ExamSectionRepository;
import com.englow3.exam.repository.ScoreConversionRepository;
import com.englow3.exam.service.impl.ExamAttemptSectionServiceImpl;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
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
    private final UserDirectory userDirectory = mock(UserDirectory.class);
    private final ExamRecordingService recordingService = mock(ExamRecordingService.class);
    private final AnswerGrader answerGrader = mock(AnswerGrader.class);
    private final TransactionTemplate transactions = mock(TransactionTemplate.class);
    private final ExamAttemptSectionService service = new ExamAttemptSectionServiceImpl(attemptRepo, sectionResultRepo,
            examRepo, examSectionRepo, conversionRepo, gradingQuery, answerRepo, answerOptionRepo, userDirectory,
            recordingService, answerGrader, transactions, JsonMapper.builderWithJackson2Defaults().build(), CLOCK);

    private final UUID userId = UUID.randomUUID();
    private final UUID authorId = UUID.randomUUID();
    private Exam exam;
    private ExamAttempt attempt;
    private final List<AttemptSectionResult> sections = new ArrayList<>();

    @BeforeEach
    void identifyCaller() {
        when(userDirectory.requireCurrentUserId()).thenReturn(userId);
        when(transactions.execute(any())).thenAnswer(invocation -> ((TransactionCallback<?>) invocation.getArgument(0))
                .doInTransaction(mock(TransactionStatus.class)));
    }

    /** The learner has started a paper with a one-week window and these sections are waiting. */
    private void sitting(ExamType examType, SectionType... sectionTypes) {
        sitting(examType, null, null, sectionTypes);
    }

    private void sitting(ExamType examType, CertificateType certificate, CertificateVariant variant,
            SectionType... sectionTypes) {
        exam = Exam.draft("Paper", "Sections", examType, certificate, variant, TargetLevel.B2, PAPER_SECONDS,
                new BigDecimal("10"), null, authorId);
        exam.allowSittingsOver(7 * 24 * 3600);
        attempt = ExamAttempt.start(exam, userId, 4, NOW);
        for (SectionType sectionType : sectionTypes) {
            sections.add(AttemptSectionResult.notStarted(attempt.getId(), sectionType, new BigDecimal("2"), 2));
        }
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(sectionResultRepo.findByExamAttemptId(attempt.getId())).thenReturn(sections);
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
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
        when(gradingQuery.load(exam.getId())).thenReturn(List.of());
        when(examSectionRepo.findFirstByExamIdAndSectionTypeOrderByOrderNo(exam.getId(), SectionType.LISTENING))
                .thenReturn(Optional.of(ExamSection.create(exam.getId(), SectionType.LISTENING, 1, BigDecimal.TEN,
                        false, SECTION_SECONDS)));

        ExamAttemptResult result = service.openSection(attempt.getId(), SectionType.LISTENING);

        assertThat(section(SectionType.LISTENING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
        assertThat(section(SectionType.LISTENING).getStartedAt()).isEqualTo(NOW);
        assertThat(section(SectionType.LISTENING).getExpiresAt()).isEqualTo(NOW.plusSeconds(SECTION_SECONDS));
        assertThat(result.sections())
                .extracting(ExamAttemptResult.SectionScore::sectionType, ExamAttemptResult.SectionScore::status)
                .containsExactly(
                        org.assertj.core.api.Assertions.tuple(SectionType.LISTENING, AttemptSectionStatus.IN_PROGRESS),
                        org.assertj.core.api.Assertions.tuple(SectionType.READING, AttemptSectionStatus.NOT_STARTED));
    }

    @Test
    void aSectionWithNoLimitOfItsOwnRunsOnThePapersDuration() {
        sitting(ExamType.MOCK, SectionType.READING);
        when(gradingQuery.load(exam.getId())).thenReturn(List.of());
        when(examSectionRepo.findFirstByExamIdAndSectionTypeOrderByOrderNo(exam.getId(), SectionType.READING))
                .thenReturn(Optional
                        .of(ExamSection.create(exam.getId(), SectionType.READING, 1, BigDecimal.TEN, false, null)));

        service.openSection(attempt.getId(), SectionType.READING);

        assertThat(section(SectionType.READING).getExpiresAt()).isEqualTo(NOW.plusSeconds(PAPER_SECONDS));
    }

    @Test
    void opensAWritingSectionLikeAnyOther() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(essay("Discuss", "Notes", 250)));

        service.openSection(attempt.getId(), SectionType.WRITING);

        assertThat(section(SectionType.WRITING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
        assertThat(section(SectionType.WRITING).getExpiresAt()).isEqualTo(NOW.plusSeconds(PAPER_SECONDS));
    }

    @Test
    void refusesASectionTheAttemptDoesNotHave() {
        sitting(ExamType.MOCK, SectionType.LISTENING);

        assertThatThrownBy(() -> service.openSection(attempt.getId(), SectionType.SPEAKING))
                .isInstanceOf(NotFoundException.class).extracting(e -> ((NotFoundException) e).getCode())
                .isEqualTo("ATTEMPT_SECTION_NOT_FOUND");
    }

    @Test
    void hidesAnAttemptOwnedByAnotherLearner() {
        sitting(ExamType.MOCK, SectionType.LISTENING);
        when(userDirectory.requireCurrentUserId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> service.openSection(attempt.getId(), SectionType.LISTENING))
                .isInstanceOf(NotFoundException.class).extracting(e -> ((NotFoundException) e).getCode())
                .isEqualTo("EXAM_ATTEMPT_NOT_FOUND");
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
        when(gradingQuery.load(exam.getId()))
                .thenReturn(List.of(first, second, choice(SectionType.READING, UUID.randomUUID(), UUID.randomUUID())));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(60));

        ExamAttemptResult result = service.submitSection(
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
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(question));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(600));
        attempt.submitSection(section(SectionType.LISTENING), new BigDecimal("3"), 3, null, NOW.minusSeconds(300));
        attempt.openSection(section(SectionType.READING), SECTION_SECONDS, NOW.minusSeconds(200));

        ExamAttemptResult result = service.submitSection(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(question.id(), List.of(right)))), SectionType.READING);

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getRawScore()).isEqualByComparingTo("4");
        assertThat(attempt.getCorrectAnswerCount()).isEqualTo(4);
        assertThat(attempt.getScoredAt()).isEqualTo(NOW);
        assertThat(result.status()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(result.rawScore()).isEqualByComparingTo("4");
    }

    @Test
    void refusesAnAnswerToAQuestionOfAnotherSectionAndStoresNothing() {
        sitting(ExamType.MOCK, SectionType.LISTENING, SectionType.READING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion reading = choice(SectionType.READING, right, wrong);
        when(gradingQuery.load(exam.getId()))
                .thenReturn(List.of(choice(SectionType.LISTENING, UUID.randomUUID(), UUID.randomUUID()), reading));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(60));

        assertThatThrownBy(() -> service.submitSection(new SubmitExamAttemptCommand(attempt.getId(),
                List.of(new SubmittedAnswer(reading.id(), List.of(right)))), SectionType.LISTENING))
                        .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                        .isEqualTo("QUESTION_NOT_IN_EXAM");
        assertThat(section(SectionType.LISTENING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void refusesASubmitOnceTheSectionsClockHasRunOutAndLeavesTheSectionToBeClosed() {
        sitting(ExamType.MOCK, SectionType.LISTENING);
        UUID right = UUID.randomUUID(), wrong = UUID.randomUUID();
        GradingQuestion question = choice(SectionType.LISTENING, right, wrong);
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(question));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(SECTION_SECONDS));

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
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(task));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(600));
        attempt.submitSection(section(SectionType.LISTENING), new BigDecimal("3"), 3, null, NOW.minusSeconds(300));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        ExamAttemptResult result = service.submitSection(handIn(new SubmittedAnswer(task.id(), List.of(), "My essay")),
                SectionType.WRITING);

        AttemptAnswer stored = storedAnswers().get(0);
        assertThat(stored.getGradingStatus()).isEqualTo(AnswerGradingStatus.AWAITING_MARKS);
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
    void anEssayUnderTheMinimumWordsIsStillHandedInAndMarked() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion task = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(task));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(task.id(), List.of(), "Far too short")), SectionType.WRITING);

        assertThat(gradingRequests(1).get(0).answerText()).isEqualTo("Far too short");
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
    }

    @Test
    void aBlankEssayIsScoredZeroAtOnceAndNeverSentToGrading() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion task = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(task));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        ExamAttemptResult result = service.submitSection(handIn(new SubmittedAnswer(task.id(), List.of(), "  \n ")),
                SectionType.WRITING);

        AttemptAnswer stored = storedAnswers().get(0);
        assertThat(stored.getGradingStatus()).isEqualTo(AnswerGradingStatus.GRADED);
        assertThat(stored.getTextAnswer()).isNull();
        assertThat(stored.getAwardedRawScore()).isEqualByComparingTo("0");
        verifyNoInteractions(answerGrader);
        assertThat(section(SectionType.WRITING).getRawScore()).isEqualByComparingTo("0");
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(result.rawScore()).isEqualByComparingTo("0");
    }

    @Test
    void anEssayQuestionLeftOutOfTheAnswersIsUnansweredAndTheOthersAreMarked() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion first = essay("Task 1", "Notes 1", 150), second = essay("Task 2", "Notes 2", 250);
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(first, second));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(second.id(), List.of(), "Only task two")),
                SectionType.WRITING);

        assertThat(storedAnswers()).extracting(AttemptAnswer::getQuestionId, AttemptAnswer::getGradingStatus)
                .containsExactlyInAnyOrder(
                        org.assertj.core.api.Assertions.tuple(first.id(), AnswerGradingStatus.GRADED),
                        org.assertj.core.api.Assertions.tuple(second.id(), AnswerGradingStatus.AWAITING_MARKS));
        assertThat(gradingRequests(1).get(0).promptSnapshot()).contains("Task 2");
        assertThat(section(SectionType.WRITING).getRawScore()).isNull();
    }

    @Test
    void sealsEachListedRecordingBeforeTheTransactionOpensAndSendsTheSealedKeyToGrading() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        GradingQuestion first = talk("Part 1"), second = talk("Part 2"), unlisted = talk("Part 3");
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(first, second, unlisted));
        when(recordingService.sealRecording(attempt.getId(), first.id())).thenReturn("sealed/first.wav");
        when(recordingService.sealRecording(attempt.getId(), second.id())).thenReturn("sealed/second.wav");
        attempt.openSection(section(SectionType.SPEAKING), SECTION_SECONDS, NOW.minusSeconds(60));

        ExamAttemptResult result = service.submitSection(
                handIn(new SubmittedAnswer(first.id(), List.of()), new SubmittedAnswer(second.id(), List.of())),
                SectionType.SPEAKING);

        var order = inOrder(recordingService, transactions);
        order.verify(recordingService).sealRecording(attempt.getId(), first.id());
        order.verify(recordingService).sealRecording(attempt.getId(), second.id());
        order.verify(transactions).execute(any());
        verify(recordingService, never()).sealRecording(attempt.getId(), unlisted.id());
        assertThat(storedAnswers())
                .extracting(AttemptAnswer::getQuestionId, AttemptAnswer::getAudioObjectKey,
                        AttemptAnswer::getGradingStatus)
                .containsExactlyInAnyOrder(
                        org.assertj.core.api.Assertions.tuple(first.id(), "sealed/first.wav",
                                AnswerGradingStatus.AWAITING_MARKS),
                        org.assertj.core.api.Assertions.tuple(second.id(), "sealed/second.wav",
                                AnswerGradingStatus.AWAITING_MARKS),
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
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(part));
        when(recordingService.sealRecording(attempt.getId(), part.id())).thenReturn("sealed/part.wav");
        attempt.openSection(section(SectionType.SPEAKING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(part.id(), List.of())), SectionType.SPEAKING);

        JsonNode snapshot = JsonMapper.builderWithJackson2Defaults().build()
                .readTree(gradingRequests(1).get(0).promptSnapshot());
        assertThat(snapshot.path("taskType").asString()).isEqualTo("PART_2");
    }

    @Test
    void aSpeakingSectionWithNoRecordingListedIsScoredZeroWithoutSealingAnything() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(talk("Part 1"), talk("Part 2")));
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
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(part));
        attempt.openSection(section(SectionType.SPEAKING), SECTION_SECONDS, NOW.minusSeconds(600));
        attempt.submitSection(section(SectionType.SPEAKING), NOW.minusSeconds(300));

        assertThatThrownBy(
                () -> service.submitSection(handIn(new SubmittedAnswer(part.id(), List.of())), SectionType.SPEAKING))
                        .isInstanceOf(ConflictException.class);

        verifyNoInteractions(recordingService, answerGrader);
        verify(transactions, never()).execute(any());
        verify(answerRepo, never()).saveAll(any());
    }

    @Test
    void doesNotSealARecordingOfAnotherSection() {
        sitting(ExamType.MOCK, SectionType.SPEAKING, SectionType.WRITING);
        GradingQuestion elsewhere = talk("Part 1");
        GradingQuestion task = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(elsewhere, task));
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
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(part));
        when(recordingService.sealRecording(attempt.getId(), part.id()))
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
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(task));
        doThrow(new BadRequestException("GRADING_REQUEST_INVALID", "Invalid")).when(answerGrader).request(any());
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        assertThatThrownBy(() -> service.submitSection(handIn(new SubmittedAnswer(task.id(), List.of(), "Essay")),
                SectionType.WRITING)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void sendsNothingToGradingForASectionThatIsNotOpen() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        GradingQuestion task = essay("Discuss", "Notes", 250);
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(task));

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
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(question));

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

        ExamAttemptResult result = service.skipSection(attempt.getId(), SectionType.SPEAKING);

        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.SKIPPED);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(result.rawScore()).isEqualByComparingTo("2");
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
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(first, second));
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
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(question));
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
        when(gradingQuery.load(exam.getId())).thenReturn(List.of(question));
        attempt.openSection(section(SectionType.LISTENING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(new SubmittedAnswer(question.id(), List.of(right))), SectionType.LISTENING);

        assertThat(section(SectionType.LISTENING).getConvertedScore()).isNull();
        assertThat(attempt.getConvertedScore()).isNull();
        verifyNoInteractions(conversionRepo);
    }

    @Test
    void aWritingSectionOfAnIeltsPaperHandedInBlankIsBandZero() {
        sitting(ExamType.MOCK, CertificateType.IELTS, CertificateVariant.ACADEMIC, SectionType.WRITING);
        when(gradingQuery.load(exam.getId()))
                .thenReturn(List.of(task(ResponseTaskType.TASK_1, "Chart"), task(ResponseTaskType.TASK_2, "Essay")));
        attempt.openSection(section(SectionType.WRITING), SECTION_SECONDS, NOW.minusSeconds(60));

        service.submitSection(handIn(), SectionType.WRITING);

        assertThat(section(SectionType.WRITING).getRawScore()).isEqualByComparingTo("0");
        assertThat(section(SectionType.WRITING).getConvertedScore()).isEqualByComparingTo("0");
        verifyNoInteractions(answerGrader);
    }

    private static Throwable catchThrowable(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        return org.assertj.core.api.Assertions.catchThrowable(call);
    }
}
