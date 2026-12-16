package com.englow3.exam.entity;

import com.englow3.support.TestExams;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.time.Duration;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

import com.englow3.shared.error.ConflictException;

/** The rules of an attempt over several sittings (D-EXAM-1): section clocks, the shared deadline, awaiting grades. */
class ExamAttemptSectionsTest {

    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    private static final int WINDOW_SECONDS = 7 * 24 * 3600;
    private static final Instant DEADLINE = NOW.plusSeconds(WINDOW_SECONDS);
    private static final Instant GRADES_DUE = DEADLINE.plus(ExamAttempt.GRADING_WINDOW);
    private static final int SECTION_SECONDS = 3600;

    /** A paper whose sections add up to three hours. */
    private static Exam paper() {
        Exam exam = TestExams.lasting(10_800, Exam.draft("IELTS Test", "Four skills", ExamType.MOCK, null, null,
                TargetLevel.B2, new BigDecimal("9.00"), null, UUID.randomUUID(), Instant.now()));
        return exam;
    }

    private static ExamAttempt attemptWithWindow() {
        Exam exam = paper();
        return ExamAttempt.start(exam, UUID.randomUUID(), 40, exam.getMaxRawScore(), Duration.ofSeconds(WINDOW_SECONDS),
                NOW);
    }

    private static AttemptSectionResult section(ExamAttempt attempt, SectionType type) {
        return AttemptSectionResult.notStarted(attempt.getId(), type, BigDecimal.TEN, 10);
    }

    private static AttemptSectionResult opened(ExamAttempt attempt, SectionType type, Instant at) {
        AttemptSectionResult section = section(attempt, type);
        attempt.openSection(section, SECTION_SECONDS, at);
        return section;
    }

    /** Handed in, with no marks yet: the shape of a Writing or Speaking section until its grade arrives. */
    private static AttemptSectionResult submitted(ExamAttempt attempt, SectionType type, Instant at) {
        AttemptSectionResult section = opened(attempt, type, at);
        attempt.submitSection(section, at);
        return section;
    }

    private static AttemptSectionResult marked(ExamAttempt attempt, SectionType type) {
        return AttemptSectionResult.of(attempt.getId(), type, new BigDecimal("8"), BigDecimal.TEN, null, 8, 10, NOW);
    }

    private static void assertRefused(ThrowingCallable call, String code) {
        assertThatThrownBy(call).isInstanceOf(ConflictException.class)
                .extracting(e -> ((ConflictException) e).getCode()).isEqualTo(code);
    }

    @Test
    void anAttemptGivenAWindowIsSectionedAndEndsWithIt() {
        ExamAttempt attempt = attemptWithWindow();

        assertThat(attempt.isSectioned()).isTrue();
        assertThat(attempt.deadline()).isEqualTo(DEADLINE);
        assertThat(attempt.getExpiresAt()).isEqualTo(DEADLINE);
    }

    @Test
    void anAttemptWithoutAWindowKeepsItsSingleClockOfTheSectionsTotal() {
        ExamAttempt attempt = ExamAttempt.start(paper(), UUID.randomUUID(), 40, NOW);

        assertThat(attempt.isSectioned()).isFalse();
        assertThat(attempt.deadline()).isNull();
        assertThat(attempt.getExpiresAt()).isEqualTo(NOW.plusSeconds(10_800));
    }

    @Test
    void settleLeavesASingleSittingToScoreAndExpire() {
        ExamAttempt attempt = ExamAttempt.start(paper(), UUID.randomUUID(), 40, NOW);
        List<AttemptSectionResult> sections = List.of(marked(attempt, SectionType.LISTENING));

        attempt.settle(sections, NOW.plusSeconds(10_800 * 100L));

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        attempt.score(new BigDecimal("8"), 8, NOW.plusSeconds(60));
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    @Test
    void anAttemptOverSeveralSittingsIsNeverAbandonedForBeingLeft() {
        ExamAttempt attempt = attemptWithWindow();

        assertThat(attempt.isAbandoned(NOW.plusSeconds(86_400), java.time.Duration.ofMinutes(2))).isFalse();
    }

    @Test
    void opensASectionAndStartsItsClock() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = section(attempt, SectionType.LISTENING);

        attempt.openSection(listening, SECTION_SECONDS, NOW.plusSeconds(60));

        assertThat(listening.getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
        assertThat(listening.getStartedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(listening.getExpiresAt()).isEqualTo(NOW.plusSeconds(60 + SECTION_SECONDS));
    }

    @Test
    void opensSectionsInAnyOrder() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult speaking = opened(attempt, SectionType.SPEAKING, NOW);
        AttemptSectionResult listening = opened(attempt, SectionType.LISTENING, NOW.plusSeconds(60));

        assertThat(speaking.getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
        assertThat(listening.getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
    }

    @Test
    void theWrittenSkillsGoInPaperOrder() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = section(attempt, SectionType.LISTENING);
        AttemptSectionResult reading = section(attempt, SectionType.READING);
        List<AttemptSectionResult> paper = List.of(listening, reading, section(attempt, SectionType.SPEAKING));

        assertRefused(() -> attempt.requireTurn(reading, paper, NOW), "SECTION_OUT_OF_ORDER");
        attempt.requireTurn(listening, paper, NOW);
        attempt.openSection(listening, SECTION_SECONDS, NOW);
        attempt.submitSection(listening, NOW.plusSeconds(60));

        attempt.requireTurn(reading, paper, NOW.plusSeconds(60));
    }

    @Test
    void aSectionWhoseClockRanOutIsOverForTheNextOne() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = opened(attempt, SectionType.LISTENING, NOW);
        AttemptSectionResult reading = section(attempt, SectionType.READING);
        List<AttemptSectionResult> paper = List.of(listening, reading);

        assertRefused(() -> attempt.requireTurn(reading, paper, NOW.plusSeconds(SECTION_SECONDS - 1)),
                "SECTION_OUT_OF_ORDER");
        attempt.requireTurn(reading, paper, NOW.plusSeconds(SECTION_SECONDS));
    }

    @Test
    void speakingGoesBeforeTheWrittenSkillsOrAfterThemButNotBetween() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = section(attempt, SectionType.LISTENING);
        AttemptSectionResult reading = section(attempt, SectionType.READING);
        AttemptSectionResult speaking = section(attempt, SectionType.SPEAKING);
        List<AttemptSectionResult> paper = List.of(listening, reading, speaking);

        attempt.requireTurn(speaking, paper, NOW);
        attempt.openSection(listening, SECTION_SECONDS, NOW);
        attempt.submitSection(listening, NOW.plusSeconds(60));
        assertRefused(() -> attempt.requireTurn(speaking, paper, NOW.plusSeconds(60)), "SECTION_OUT_OF_ORDER");
        attempt.openSection(reading, SECTION_SECONDS, NOW.plusSeconds(60));
        attempt.submitSection(reading, NOW.plusSeconds(120));

        attempt.requireTurn(speaking, paper, NOW.plusSeconds(120));
    }

    @Test
    void noSectionOpensWhileAnotherOnesClockRuns() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult speaking = opened(attempt, SectionType.SPEAKING, NOW);
        AttemptSectionResult listening = section(attempt, SectionType.LISTENING);

        assertRefused(() -> attempt.requireTurn(listening, List.of(listening, speaking), NOW.plusSeconds(60)),
                "SECTION_OUT_OF_ORDER");
    }

    @Test
    void aSittingPastItsDeadlineSaysSoBeforeAnyTurn() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = section(attempt, SectionType.LISTENING);
        AttemptSectionResult reading = section(attempt, SectionType.READING);

        assertRefused(() -> attempt.requireTurn(reading, List.of(listening, reading), DEADLINE),
                "ATTEMPT_DEADLINE_PASSED");
    }

    @Test
    void aPracticeTakesItsSectionsInAnyOrder() {
        ExamAttempt practice = sectionedPractice(900);
        AttemptSectionResult listening = section(practice, SectionType.LISTENING);
        AttemptSectionResult speaking = opened(practice, SectionType.SPEAKING, NOW);
        AttemptSectionResult reading = section(practice, SectionType.READING);

        practice.requireTurn(reading, List.of(listening, reading, speaking), NOW);
    }

    @Test
    void refusesToOpenASectionTwice() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = opened(attempt, SectionType.LISTENING, NOW);

        assertRefused(() -> attempt.openSection(listening, SECTION_SECONDS, NOW.plusSeconds(60)),
                "SECTION_NOT_OPENABLE");
    }

    @Test
    void refusesToOpenASectionAfterTheDeadline() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = section(attempt, SectionType.LISTENING);

        assertRefused(() -> attempt.openSection(listening, SECTION_SECONDS, DEADLINE), "ATTEMPT_DEADLINE_PASSED");
        assertThat(listening.getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
    }

    @Test
    void refusesToOpenASectionOnceTheAttemptIsSubmitted() {
        ExamAttempt attempt = attemptWithWindow();
        attempt.score(new BigDecimal("8"), 8, NOW.plusSeconds(60));
        AttemptSectionResult listening = section(attempt, SectionType.LISTENING);

        assertRefused(() -> attempt.openSection(listening, SECTION_SECONDS, NOW.plusSeconds(120)), "ATTEMPT_NOT_OPEN");
    }

    @Test
    void capsTheSectionClockAtTheDeadline() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = section(attempt, SectionType.LISTENING);

        attempt.openSection(listening, SECTION_SECONDS, DEADLINE.minusSeconds(600));

        assertThat(listening.getExpiresAt()).isEqualTo(DEADLINE);
    }

    @Test
    void submitsAnOpenSectionAndRecordsWhen() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = opened(attempt, SectionType.LISTENING, NOW);

        attempt.submitSection(listening, NOW.plusSeconds(900));

        assertThat(listening.getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(listening.getSubmittedAt()).isEqualTo(NOW.plusSeconds(900));
    }

    @Test
    void submitsASectionMarkedOnTheSpotWithItsPoints() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = opened(attempt, SectionType.LISTENING, NOW);

        attempt.submitSection(listening, new BigDecimal("7"), 7, null, NOW.plusSeconds(900));
        attempt.settle(List.of(listening), NOW.plusSeconds(900));

        assertThat(listening.getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(listening.getRawScore()).isEqualByComparingTo("7");
        assertThat(listening.getCorrectAnswerCount()).isEqualTo(7);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getRawScore()).isEqualByComparingTo("7");
    }

    @Test
    void recordsNoPointsForASectionThatCannotBeSubmitted() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = section(attempt, SectionType.LISTENING);

        assertRefused(() -> attempt.submitSection(listening, new BigDecimal("7"), 7, null, NOW), "SECTION_NOT_OPEN");
        assertThat(listening.getRawScore()).isNull();
    }

    @Test
    void locksASectionOnceSubmitted() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = submitted(attempt, SectionType.LISTENING, NOW);

        assertRefused(() -> attempt.submitSection(listening, NOW.plusSeconds(60)), "SECTION_NOT_OPEN");
    }

    @Test
    void refusesToSubmitASectionThatWasNeverOpened() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = section(attempt, SectionType.LISTENING);

        assertRefused(() -> attempt.submitSection(listening, NOW), "SECTION_NOT_OPEN");
    }

    @Test
    void refusesToSubmitASectionOnceItHasExpired() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = opened(attempt, SectionType.LISTENING, NOW);
        attempt.expireSection(listening, NOW.plusSeconds(SECTION_SECONDS));

        assertRefused(() -> attempt.submitSection(listening, NOW.plusSeconds(SECTION_SECONDS + 1)), "SECTION_NOT_OPEN");
    }

    @Test
    void refusesToSubmitASectionOnceTheAttemptIsOver() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = opened(attempt, SectionType.LISTENING, NOW);
        attempt.score(new BigDecimal("8"), 8, NOW.plusSeconds(60));

        assertRefused(() -> attempt.submitSection(listening, NOW.plusSeconds(120)), "ATTEMPT_NOT_OPEN");
    }

    @Test
    void expiresASectionOnceItsClockHasRun() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = opened(attempt, SectionType.LISTENING, NOW);

        attempt.expireSection(listening, NOW.plusSeconds(SECTION_SECONDS));

        assertThat(listening.getStatus()).isEqualTo(AttemptSectionStatus.EXPIRED);
    }

    @Test
    void doesNotExpireASectionBeforeItsClockHasRun() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = opened(attempt, SectionType.LISTENING, NOW);

        attempt.expireSection(listening, NOW.plusSeconds(SECTION_SECONDS - 1));

        assertThat(listening.getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
    }

    @Test
    void aSectionIsOverdueOnlyWhileItIsOpenAndItsClockHasRunOut() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult open = opened(attempt, SectionType.LISTENING, NOW);
        AttemptSectionResult waiting = section(attempt, SectionType.READING);
        AttemptSectionResult handedIn = submitted(attempt, SectionType.WRITING, NOW);

        assertThat(open.isOverdue(NOW.plusSeconds(SECTION_SECONDS - 1))).isFalse();
        assertThat(open.isOverdue(NOW.plusSeconds(SECTION_SECONDS))).isTrue();
        assertThat(waiting.isOverdue(NOW.plusSeconds(SECTION_SECONDS))).isFalse();
        assertThat(handedIn.isOverdue(NOW.plusSeconds(SECTION_SECONDS))).isFalse();
        attempt.expireSection(open, NOW.plusSeconds(SECTION_SECONDS));
        assertThat(open.isOverdue(NOW.plusSeconds(SECTION_SECONDS))).isFalse();
    }

    @Test
    void anOpenSectionOnItsClockTakesAnswers() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult speaking = opened(attempt, SectionType.SPEAKING, NOW);

        attempt.requireSectionOpen(speaking, NOW.plusSeconds(SECTION_SECONDS - 1));

        assertThat(speaking.getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
    }

    @Test
    void aSectionNobodyOpenedTakesNoAnswers() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult speaking = section(attempt, SectionType.SPEAKING);

        assertRefused(() -> attempt.requireSectionOpen(speaking, NOW), "SECTION_NOT_OPEN");
    }

    @Test
    void aSubmittedSectionTakesNoAnswers() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult speaking = submitted(attempt, SectionType.SPEAKING, NOW);

        assertRefused(() -> attempt.requireSectionOpen(speaking, NOW.plusSeconds(60)), "SECTION_NOT_OPEN");
    }

    @Test
    void aSectionTakesNoAnswersOnceItsClockHasRunOutEvenBeforeItIsClosed() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult speaking = opened(attempt, SectionType.SPEAKING, NOW);

        assertRefused(() -> attempt.requireSectionOpen(speaking, NOW.plusSeconds(SECTION_SECONDS)), "SECTION_TIME_UP");
    }

    @Test
    void anAttemptThatIsOverTakesNoAnswersInAnyOfItsSections() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult speaking = opened(attempt, SectionType.SPEAKING, NOW);
        attempt.score(new BigDecimal("8"), 8, NOW.plusSeconds(60));

        assertRefused(() -> attempt.requireSectionOpen(speaking, NOW.plusSeconds(120)), "ATTEMPT_NOT_OPEN");
    }

    @Test
    void anOpenSectionOnItsClockTakesDraftAnswers() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult writing = opened(attempt, SectionType.WRITING, NOW);

        attempt.requireSectionEditable(writing, NOW.plusSeconds(SECTION_SECONDS - 1));

        assertThat(writing.getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
    }

    @Test
    void aSectionTakesNoDraftOnceItsClockHasRunOutEvenBeforeItIsClosed() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult writing = opened(attempt, SectionType.WRITING, NOW);

        assertRefused(() -> attempt.requireSectionEditable(writing, NOW.plusSeconds(SECTION_SECONDS)),
                "SECTION_EXPIRED");
    }

    @Test
    void aSectionNobodyOpenedOrAlreadyHandedInTakesNoDraft() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult notOpened = section(attempt, SectionType.WRITING);
        AttemptSectionResult handedIn = submitted(attempt, SectionType.SPEAKING, NOW);

        assertRefused(() -> attempt.requireSectionEditable(notOpened, NOW), "SECTION_NOT_OPEN");
        assertRefused(() -> attempt.requireSectionEditable(handedIn, NOW.plusSeconds(60)), "SECTION_NOT_OPEN");
    }

    @Test
    void anAttemptThatIsOverTakesNoDraftInAnyOfItsSections() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult writing = opened(attempt, SectionType.WRITING, NOW);
        attempt.score(new BigDecimal("8"), 8, NOW.plusSeconds(60));

        assertRefused(() -> attempt.requireSectionEditable(writing, NOW.plusSeconds(120)), "ATTEMPT_NOT_OPEN");
    }

    @Test
    void onlyAnAttemptStartedSectionedIsSectioned() {
        Exam exam = paper();
        ExamAttempt single = ExamAttempt.start(exam, java.util.UUID.randomUUID(), 1, NOW);
        ExamAttempt practice = ExamAttempt.startSectionedPractice(exam, java.util.UUID.randomUUID(),
                java.util.Set.of(java.util.UUID.randomUUID()), 1, BigDecimal.TEN, 30, NOW);

        assertThat(single.isSectioned()).isFalse();
        assertThat(practice.isSectioned()).isTrue();
        assertThat(attemptWithWindow().isSectioned()).isTrue();
    }

    @Test
    void skipsTheSpeakingSectionOfALevelCheck() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult speaking = section(attempt, SectionType.SPEAKING);

        attempt.skipSection(speaking, ExamType.LEVEL_CHECK, NOW);

        assertThat(speaking.getStatus()).isEqualTo(AttemptSectionStatus.SKIPPED);
    }

    @Test
    void refusesToSkipListeningOfALevelCheck() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = section(attempt, SectionType.LISTENING);

        assertRefused(() -> attempt.skipSection(listening, ExamType.LEVEL_CHECK, NOW), "SECTION_NOT_SKIPPABLE");
    }

    @Test
    void refusesToSkipSpeakingOfAnIeltsPaper() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult speaking = section(attempt, SectionType.SPEAKING);

        assertRefused(() -> attempt.skipSection(speaking, ExamType.MOCK, NOW), "SECTION_NOT_SKIPPABLE");
    }

    @Test
    void refusesToSkipASectionAlreadyOpened() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult speaking = opened(attempt, SectionType.SPEAKING, NOW);

        assertRefused(() -> attempt.skipSection(speaking, ExamType.LEVEL_CHECK, NOW), "SECTION_NOT_SKIPPABLE");
    }

    @Test
    void refusesToSkipOnceTheDeadlineHasPassed() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult speaking = section(attempt, SectionType.SPEAKING);

        assertRefused(() -> attempt.skipSection(speaking, ExamType.LEVEL_CHECK, DEADLINE), "ATTEMPT_DEADLINE_PASSED");
        assertThat(speaking.getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
    }

    @Test
    void takesAHandInWithinTheGraceAfterTheSectionsClockAndDatesItAtTheClocksEnd() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult writing = opened(attempt, SectionType.WRITING, NOW);
        Instant late = writing.getExpiresAt().plus(ExamAttempt.HAND_IN_GRACE).minusMillis(1);

        attempt.requireHandInOpen(writing, late);

        assertThat(writing.handedInAt(late)).isEqualTo(writing.getExpiresAt());
        assertThat(writing.handedInAt(NOW.plusSeconds(60))).isEqualTo(NOW.plusSeconds(60));
    }

    @Test
    void refusesAHandInOnceTheGraceHasRunOutButStillRefusesDraftsAtTheClock() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult writing = opened(attempt, SectionType.WRITING, NOW);

        assertRefused(() -> attempt.requireHandInOpen(writing, writing.getExpiresAt().plus(ExamAttempt.HAND_IN_GRACE)),
                "SECTION_TIME_UP");
        assertRefused(() -> attempt.requireSectionEditable(writing, writing.getExpiresAt()), "SECTION_EXPIRED");
        assertRefused(() -> attempt.requireSectionOpen(writing, writing.getExpiresAt()), "SECTION_TIME_UP");
    }

    @Test
    void refusesAHandInOfASectionNobodyOpened() {
        ExamAttempt attempt = attemptWithWindow();

        assertRefused(() -> attempt.requireHandInOpen(section(attempt, SectionType.WRITING), NOW), "SECTION_NOT_OPEN");
    }

    @Test
    void sectionsSubmittedOrSkippedAreAllRequiredSectionsIn() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult reading = submitted(attempt, SectionType.READING, NOW);
        AttemptSectionResult speaking = section(attempt, SectionType.SPEAKING);
        attempt.skipSection(speaking, ExamType.LEVEL_CHECK, NOW);

        assertThat(attempt.allRequiredSectionsIn(List.of(reading, speaking))).isTrue();
    }

    @Test
    void aSectionStillToBeSatIsNotIn() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult reading = submitted(attempt, SectionType.READING, NOW);
        AttemptSectionResult listening = opened(attempt, SectionType.LISTENING, NOW);

        assertThat(attempt.allRequiredSectionsIn(List.of(reading, listening))).isFalse();
    }

    @Test
    void anAttemptWithNoSectionsIsNotComplete() {
        assertThat(attemptWithWindow().allRequiredSectionsIn(List.of())).isFalse();
    }

    @Test
    void awaitsGradesOnceEveryRequiredSectionIsInButMarksArePending() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult reading = submitted(attempt, SectionType.READING, NOW.plusSeconds(100));
        AttemptSectionResult writing = submitted(attempt, SectionType.WRITING, NOW.plusSeconds(200));

        attempt.settle(List.of(reading, writing), NOW.plusSeconds(300));

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
        assertThat(attempt.getSubmittedAt()).isEqualTo(NOW.plusSeconds(200));
    }

    @Test
    void staysInProgressWhileARequiredSectionIsStillToCome() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult reading = submitted(attempt, SectionType.READING, NOW);
        AttemptSectionResult writing = section(attempt, SectionType.WRITING);

        attempt.settle(List.of(reading, writing), DEADLINE.minusSeconds(1));

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
    }

    @Test
    void isScoredOnceEverySectionIsMarked() {
        ExamAttempt attempt = attemptWithWindow();
        List<AttemptSectionResult> sections = List.of(marked(attempt, SectionType.LISTENING),
                marked(attempt, SectionType.READING));

        attempt.settle(sections, NOW.plusSeconds(600));

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getRawScore()).isEqualByComparingTo("16");
        assertThat(attempt.getCorrectAnswerCount()).isEqualTo(16);
        assertThat(attempt.getScoredAt()).isEqualTo(NOW.plusSeconds(600));
    }

    @Test
    void isScoredWhenTheLastMarksArriveAfterAwaitingGrades() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult reading = marked(attempt, SectionType.READING);
        attempt.settle(List.of(reading, submitted(attempt, SectionType.WRITING, NOW)), NOW.plusSeconds(60));
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);

        attempt.settle(List.of(reading, marked(attempt, SectionType.WRITING)), NOW.plusSeconds(120));

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
    }

    @Test
    void aSkippedSectionDoesNotHoldBackScoring() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult speaking = section(attempt, SectionType.SPEAKING);
        attempt.skipSection(speaking, ExamType.LEVEL_CHECK, NOW);

        attempt.settle(List.of(marked(attempt, SectionType.READING), speaking), NOW.plusSeconds(60));

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getRawScore()).isEqualByComparingTo("8");
    }

    @Test
    void expiresWhenTheDeadlinePassesWithARequiredSectionMissing() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult reading = submitted(attempt, SectionType.READING, NOW);
        AttemptSectionResult writing = section(attempt, SectionType.WRITING);

        attempt.settle(List.of(reading, writing), DEADLINE);

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
        assertThat(writing.getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
    }

    @Test
    void aSectionStillOpenPastItsClockKeepsTheAttemptOpenAfterTheDeadlineUntilItsDraftIsHandedIn() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult reading = submitted(attempt, SectionType.READING, NOW);
        AttemptSectionResult listening = opened(attempt, SectionType.LISTENING, NOW);
        AttemptSectionResult writing = section(attempt, SectionType.WRITING);

        attempt.settle(List.of(reading, listening, writing), DEADLINE);

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        assertThat(listening.getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);

        attempt.submitSection(listening, listening.getExpiresAt());
        attempt.settle(List.of(reading, listening, writing), DEADLINE);

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
    }

    @Test
    void staysAwaitingGradesLongAfterTheExpectedGradingDate() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult reading = marked(attempt, SectionType.READING);
        List<AttemptSectionResult> sections = List.of(reading, submitted(attempt, SectionType.WRITING, NOW));

        attempt.settle(sections, GRADES_DUE.plusSeconds(30 * 24 * 3600));

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
        assertThat(attempt.getSubmittedAt()).isEqualTo(NOW);
        assertThat(attempt.getScoredAt()).isNull();
    }

    @Test
    void isScoredWhenAMarkArrivesAfterTheExpectedGradingDate() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult reading = marked(attempt, SectionType.READING);
        attempt.settle(List.of(reading, submitted(attempt, SectionType.WRITING, NOW)), GRADES_DUE);

        attempt.settle(List.of(reading, marked(attempt, SectionType.WRITING)), GRADES_DUE.plusSeconds(60));

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getScoredAt()).isEqualTo(GRADES_DUE.plusSeconds(60));
    }

    @Test
    void aMarkArrivingAfterExpiryDoesNotReviveTheAttempt() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult reading = section(attempt, SectionType.READING);
        attempt.settle(List.of(submitted(attempt, SectionType.WRITING, NOW), reading), DEADLINE);
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);

        attempt.settle(List.of(marked(attempt, SectionType.WRITING), reading), DEADLINE.plusSeconds(60));

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
    }

    private static AttemptSectionResult banded(ExamAttempt attempt, SectionType type, String band) {
        return AttemptSectionResult.of(attempt.getId(), type, new BigDecimal("8"), BigDecimal.TEN, new BigDecimal(band),
                8, 10, NOW);
    }

    private static AttemptAnswer answerMarked(ExamAttempt attempt, String points) {
        AttemptAnswer answer = AttemptAnswer.written(attempt.getId(), UUID.randomUUID(), "My essay", NOW);
        answer.recordGrade(new BigDecimal(points), NOW.plusSeconds(60), 1);
        return answer;
    }

    @Test
    void scoresASectionFromTheMarksOfItsAnswers() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult writing = submitted(attempt, SectionType.WRITING, NOW);

        attempt.scoreSection(writing, List.of(answerMarked(attempt, "6"), answerMarked(attempt, "4")),
                new BigDecimal("6.5"));

        assertThat(writing.getRawScore()).isEqualByComparingTo("10");
        assertThat(writing.getCorrectAnswerCount()).isZero();
        assertThat(writing.getConvertedScore()).isEqualByComparingTo("6.5");
        assertThat(writing.isAwaitingGrade()).isFalse();
        assertThat(writing.getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
    }

    @Test
    void refusesToScoreASectionWhileAnAnswerAwaitsMarks() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult writing = submitted(attempt, SectionType.WRITING, NOW);
        AttemptAnswer waiting = AttemptAnswer.written(attempt.getId(), UUID.randomUUID(), "My essay", NOW);

        assertRefused(() -> attempt.scoreSection(writing, List.of(answerMarked(attempt, "6"), waiting), null),
                "SECTION_GRADES_PENDING");
        assertThat(writing.getRawScore()).isNull();
        assertThat(writing.isAwaitingGrade()).isTrue();
    }

    @Test
    void aCorrectionReplacesThePointsAndBandOfAScoredSection() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult writing = submitted(attempt, SectionType.WRITING, NOW);
        attempt.scoreSection(writing, List.of(answerMarked(attempt, "6")), new BigDecimal("6.0"));

        attempt.scoreSection(writing, List.of(answerMarked(attempt, "8")), new BigDecimal("8.0"));

        assertThat(writing.getRawScore()).isEqualByComparingTo("8");
        assertThat(writing.getConvertedScore()).isEqualByComparingTo("8.0");
    }

    @Test
    void theOverallBandIsTheIeltsMeanOfTheFourSectionBands() {
        ExamAttempt attempt = attemptWithWindow();
        List<AttemptSectionResult> sections = List.of(banded(attempt, SectionType.LISTENING, "7.0"),
                banded(attempt, SectionType.READING, "6.5"), banded(attempt, SectionType.WRITING, "6.0"),
                banded(attempt, SectionType.SPEAKING, "6.0"));

        attempt.settle(sections, NOW.plusSeconds(600));

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getConvertedScore()).isEqualByComparingTo("6.5");
    }

    @Test
    void thereIsNoOverallBandUnlessEveryOfTheFourSkillsHasABand() {
        ExamAttempt attempt = attemptWithWindow();
        List<AttemptSectionResult> sections = List.of(banded(attempt, SectionType.LISTENING, "7.0"),
                banded(attempt, SectionType.READING, "6.5"), banded(attempt, SectionType.WRITING, "6.0"),
                marked(attempt, SectionType.SPEAKING));

        attempt.settle(sections, NOW.plusSeconds(600));

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getConvertedScore()).isNull();
    }

    @Test
    void thereIsNoOverallBandForAPaperWithoutAllFourSkills() {
        ExamAttempt attempt = attemptWithWindow();
        List<AttemptSectionResult> sections = List.of(banded(attempt, SectionType.LISTENING, "7.0"),
                banded(attempt, SectionType.READING, "6.5"));

        attempt.settle(sections, NOW.plusSeconds(600));

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getConvertedScore()).isNull();
    }

    @Test
    void aCorrectionAfterScoringFollowsTheSectionsAndKeepsTheScoredTime() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult writing = banded(attempt, SectionType.WRITING, "6.0");
        List<AttemptSectionResult> sections = List.of(banded(attempt, SectionType.LISTENING, "7.0"),
                banded(attempt, SectionType.READING, "6.5"), writing, banded(attempt, SectionType.SPEAKING, "6.0"));
        attempt.settle(sections, NOW.plusSeconds(600));
        assertThat(attempt.getConvertedScore()).isEqualByComparingTo("6.5");

        attempt.scoreSection(writing, List.of(answerMarked(attempt, "9")), new BigDecimal("9.0"));
        attempt.settle(sections, NOW.plusSeconds(86_400));

        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(attempt.getScoredAt()).isEqualTo(NOW.plusSeconds(600));
        assertThat(attempt.getConvertedScore()).isEqualByComparingTo("7.0");
        assertThat(attempt.getRawScore()).isEqualByComparingTo("33");
    }

    // ---- a practice of Writing or Speaking parts: sectioned, with its own expiry as the deadline ----

    private static ExamAttempt sectionedPractice(Integer limitSeconds) {
        return ExamAttempt.startSectionedPractice(paper(), UUID.randomUUID(), List.of(UUID.randomUUID()), 1,
                BigDecimal.TEN, limitSeconds, NOW);
    }

    @Test
    void anUntimedSectionedPracticeHasItsDayLongWindowAsDeadline() {
        ExamAttempt practice = sectionedPractice(null);

        assertThat(practice.isPractice()).isTrue();
        assertThat(practice.deadline()).isEqualTo(NOW.plus(ExamAttempt.UNTIMED_PRACTICE_WINDOW))
                .isEqualTo(practice.getExpiresAt());
        assertThat(practice.isAbandoned(NOW.plusSeconds(86_000), java.time.Duration.ofMinutes(2))).isFalse();
    }

    @Test
    void aTimedSectionedPracticeHasTheLearnersLimitAsDeadline() {
        ExamAttempt practice = sectionedPractice(900);

        assertThat(practice.deadline()).isEqualTo(NOW.plusSeconds(900)).isEqualTo(practice.getExpiresAt());
    }

    @Test
    void aPracticeHandedInWholeKeepsNoDeadline() {
        ExamAttempt practice = ExamAttempt.startPractice(paper(), UUID.randomUUID(), List.of(UUID.randomUUID()), 1,
                BigDecimal.ONE, 900, NOW);

        assertThat(practice.deadline()).isNull();
        assertThat(practice.getExpiresAt()).isEqualTo(NOW.plusSeconds(900));
    }

    @Test
    void aTimedPracticeNeverGivesASectionMoreThanTheTimeItHasLeft() {
        ExamAttempt practice = sectionedPractice(900);
        AttemptSectionResult writing = section(practice, SectionType.WRITING);

        practice.openSection(writing, SECTION_SECONDS, NOW.plusSeconds(300));

        assertThat(writing.getExpiresAt()).isEqualTo(NOW.plusSeconds(900));
    }

    @Test
    void aSectionOfAnUntimedPracticeStaysOpenUntilThePracticeEnds() {
        ExamAttempt practice = sectionedPractice(null);
        AttemptSectionResult speaking = section(practice, SectionType.SPEAKING);

        practice.openSection(speaking, SECTION_SECONDS, NOW.plusSeconds(60));

        assertThat(speaking.getExpiresAt()).isEqualTo(NOW.plus(ExamAttempt.UNTIMED_PRACTICE_WINDOW));
    }

    @Test
    void aSectionOfATimedPracticeRunsOnThePracticeClockRatherThanThePapers() {
        ExamAttempt practice = sectionedPractice(2 * SECTION_SECONDS);
        AttemptSectionResult listening = section(practice, SectionType.LISTENING);

        practice.openSection(listening, SECTION_SECONDS, NOW.plusSeconds(60));

        assertThat(listening.getExpiresAt()).isEqualTo(NOW.plusSeconds(2 * SECTION_SECONDS));
    }

    @Test
    void aPracticeSetAsideClosesWhatWasNotHandedInAndEnds() {
        ExamAttempt practice = sectionedPractice(null);
        AttemptSectionResult listening = submitted(practice, SectionType.LISTENING, NOW.plusSeconds(60));
        AttemptSectionResult writing = opened(practice, SectionType.WRITING, NOW.plusSeconds(120));
        AttemptSectionResult speaking = section(practice, SectionType.SPEAKING);

        practice.setAside(List.of(listening, writing, speaking));

        assertThat(practice.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
        assertThat(listening.getStatus()).isEqualTo(AttemptSectionStatus.SUBMITTED);
        assertThat(writing.getStatus()).isEqualTo(AttemptSectionStatus.EXPIRED);
        assertThat(speaking.getStatus()).isEqualTo(AttemptSectionStatus.EXPIRED);
    }

    @Test
    void aPracticeAlreadyOverIsLeftAsItIsWhenSetAside() {
        ExamAttempt practice = sectionedPractice(null);
        AttemptSectionResult writing = submitted(practice, SectionType.WRITING, NOW.plusSeconds(60));
        practice.settle(List.of(writing), NOW.plusSeconds(60));

        practice.setAside(List.of(writing));

        assertThat(practice.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
    }

    @Test
    void aFullAttemptWithAWindowCannotBeSetAside() {
        ExamAttempt attempt = attemptWithWindow();
        AttemptSectionResult listening = opened(attempt, SectionType.LISTENING, NOW);

        assertRefused(() -> attempt.setAside(List.of(listening)), "ATTEMPT_NOT_REPLACEABLE");
        assertThat(attempt.getStatus()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        assertThat(listening.getStatus()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
    }

    @Test
    void aSectionOfAPracticeCannotBeOpenedOnceThePracticeIsOver() {
        ExamAttempt practice = sectionedPractice(900);
        AttemptSectionResult writing = section(practice, SectionType.WRITING);

        assertRefused(() -> practice.openSection(writing, SECTION_SECONDS, NOW.plusSeconds(900)),
                "ATTEMPT_DEADLINE_PASSED");
    }

    @Test
    void aSectionedPracticeIsSettledOnlyOverTheSectionsItCovers() {
        ExamAttempt practice = sectionedPractice(null);
        AttemptSectionResult writing = submitted(practice, SectionType.WRITING, NOW.plusSeconds(100));

        practice.settle(List.of(writing), NOW.plusSeconds(200));
        assertThat(practice.getStatus()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);

        practice.scoreSection(writing, List.of(answerMarked(practice, "6.67")), null);
        practice.settle(List.of(writing), NOW.plusSeconds(300));

        assertThat(practice.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(practice.getRawScore()).isEqualByComparingTo("6.67");
        assertThat(practice.getScorePercentage()).isEqualByComparingTo("66.70");
        assertThat(practice.getConvertedScore()).isNull();
    }

    @Test
    void aPracticeNeverHasAnOverallBandHoweverManySkillsItCovers() {
        ExamAttempt practice = sectionedPractice(null);
        List<AttemptSectionResult> sections = List.of(banded(practice, SectionType.LISTENING, "7.0"),
                banded(practice, SectionType.READING, "6.5"), banded(practice, SectionType.WRITING, "6.0"),
                banded(practice, SectionType.SPEAKING, "6.0"));

        practice.settle(sections, NOW.plusSeconds(600));

        assertThat(practice.getStatus()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(practice.getConvertedScore()).isNull();
    }

    @Test
    void aSectionedPracticeLeftPastItsDeadlineWithASectionMissingExpires() {
        ExamAttempt practice = sectionedPractice(900);
        AttemptSectionResult writing = section(practice, SectionType.WRITING);

        practice.settle(List.of(writing), NOW.plusSeconds(900));

        assertThat(practice.getStatus()).isEqualTo(ExamAttemptStatus.EXPIRED);
        assertThat(writing.getStatus()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
    }
}
