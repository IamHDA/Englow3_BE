package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.dto.result.ExamAttemptResult;
import com.englow3.exam.entity.AttemptAnswer;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.ExamSection;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.QuestionType;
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
import com.englow3.exam.service.impl.ExamAttemptSectionServiceImpl;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.UserDirectory;

class ExamAttemptSectionServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-26T10:00:00Z"), ZoneOffset.UTC);
    private static final Instant NOW = CLOCK.instant();
    private static final int PAPER_SECONDS = 10_800;
    private static final int SECTION_SECONDS = 1800;

    private final ExamAttemptRepository attemptRepo = mock(ExamAttemptRepository.class);
    private final AttemptSectionResultRepository sectionResultRepo = mock(AttemptSectionResultRepository.class);
    private final ExamRepository examRepo = mock(ExamRepository.class);
    private final ExamSectionRepository examSectionRepo = mock(ExamSectionRepository.class);
    private final ExamGradingQuery gradingQuery = mock(ExamGradingQuery.class);
    private final AttemptAnswerRepository answerRepo = mock(AttemptAnswerRepository.class);
    private final AttemptAnswerOptionRepository answerOptionRepo = mock(AttemptAnswerOptionRepository.class);
    private final UserDirectory userDirectory = mock(UserDirectory.class);
    private final ExamAttemptSectionService service = new ExamAttemptSectionServiceImpl(attemptRepo, sectionResultRepo,
            examRepo, examSectionRepo, gradingQuery, answerRepo, answerOptionRepo, userDirectory, CLOCK);

    private final UUID userId = UUID.randomUUID();
    private Exam exam;
    private ExamAttempt attempt;
    private final List<AttemptSectionResult> sections = new ArrayList<>();

    @BeforeEach
    void identifyCaller() {
        when(userDirectory.requireCurrentUserId()).thenReturn(userId);
    }

    /** The learner has started a paper with a one-week window and these sections are waiting. */
    private void sitting(ExamType examType, SectionType... sectionTypes) {
        exam = Exam.draft("Paper", "Sections", examType, null, null, TargetLevel.B2, PAPER_SECONDS,
                new BigDecimal("10"), null, UUID.randomUUID());
        exam.allowSittingsOver(7 * 24 * 3600);
        attempt = ExamAttempt.start(exam, userId, 4, NOW);
        for (SectionType sectionType : sectionTypes) {
            sections.add(AttemptSectionResult.notStarted(attempt.getId(), sectionType, new BigDecimal("2"), 2));
        }
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        when(sectionResultRepo.findByExamAttemptId(attempt.getId())).thenReturn(sections);
        when(examRepo.findById(exam.getId())).thenReturn(Optional.of(exam));
    }

    private AttemptSectionResult section(SectionType sectionType) {
        return sections.stream().filter(section -> section.getSectionType() == sectionType).findFirst().orElseThrow();
    }

    private static GradingQuestion choice(SectionType sectionType, UUID correct, UUID wrong) {
        return new GradingQuestion(UUID.randomUUID(), QuestionType.SINGLE_CHOICE, BigDecimal.ONE, null,
                List.of(new GradingOption(correct, true, null), new GradingOption(wrong, false, null)),
                UUID.randomUUID(), sectionType, List.of());
    }

    private static GradingQuestion response(SectionType sectionType, QuestionType type) {
        return new GradingQuestion(UUID.randomUUID(), type, BigDecimal.TEN, null, List.of(), UUID.randomUUID(),
                sectionType, List.of());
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
    void refusesToOpenASectionThatNeedsGradingAndLeavesItWaiting() {
        sitting(ExamType.MOCK, SectionType.WRITING);
        when(gradingQuery.load(exam.getId()))
                .thenReturn(List.of(response(SectionType.WRITING, QuestionType.WRITTEN_RESPONSE)));

        assertThat(
                conflictOf(catchThrowable(() -> service.openSection(attempt.getId(), SectionType.WRITING))).getCode())
                        .isEqualTo("SECTION_NEEDS_GRADING");
        assertThat(section(SectionType.WRITING).getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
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
        attempt.submitSection(section(SectionType.LISTENING), new BigDecimal("3"), 3, NOW.minusSeconds(300));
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
    void refusesToSubmitASectionThatNeedsGrading() {
        sitting(ExamType.MOCK, SectionType.SPEAKING);
        when(gradingQuery.load(exam.getId()))
                .thenReturn(List.of(response(SectionType.SPEAKING, QuestionType.SPOKEN_RESPONSE)));
        attempt.openSection(section(SectionType.SPEAKING), SECTION_SECONDS, NOW.minusSeconds(60));

        assertThat(conflictOf(catchThrowable(() -> service
                .submitSection(new SubmitExamAttemptCommand(attempt.getId(), List.of()), SectionType.SPEAKING)))
                        .getCode()).isEqualTo("SECTION_NEEDS_GRADING");
        assertThat(section(SectionType.SPEAKING).getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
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
        attempt.submitSection(section(SectionType.READING), new BigDecimal("2"), 2, NOW.minusSeconds(60));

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

    private static Throwable catchThrowable(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        return org.assertj.core.api.Assertions.catchThrowable(call);
    }
}
