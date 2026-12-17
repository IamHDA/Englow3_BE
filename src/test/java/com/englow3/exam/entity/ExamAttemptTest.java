package com.englow3.exam.entity;

import com.englow3.support.TestExams;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;

class ExamAttemptTest {

    private static final Instant NOW = Instant.parse("2026-10-21T10:00:00Z");

    /** A paper that declares 9 (a band scale) over questions worth 80 in all. */
    private static Exam bandScaledPaper() {
        Exam exam = TestExams.lasting(7200, Exam.draft("IELTS Test", "Band scale", ExamType.MOCK, null, null,
                TargetLevel.B2, new BigDecimal("9.00"), new BigDecimal("6.5"), UUID.randomUUID(), Instant.now()));
        return exam;
    }

    /**
     * A full attempt is scored out of what the questions carry. Out of the declared 9, eighty correct answers read as
     * 888% - the figure a learner saw as a completion rate above a hundred.
     */
    @Test
    void scoresAFullAttemptOutOfWhatTheQuestionsAreWorth() {
        ExamAttempt attempt = ExamAttempt.start(bandScaledPaper(), UUID.randomUUID(), 80, new BigDecimal("80"), null,
                NOW);

        attempt.score(new BigDecimal("80"), 80, NOW.plusSeconds(600));

        assertThat(attempt.getMaxRawScore()).isEqualByComparingTo("80");
        assertThat(attempt.getScorePercentage()).isEqualByComparingTo("100");
    }

    @Test
    void neverReportsMoreThanAHundredPercent() {
        ExamAttempt attempt = ExamAttempt.start(bandScaledPaper(), UUID.randomUUID(), 80, NOW);

        attempt.score(new BigDecimal("80"), 80, NOW.plusSeconds(600));

        assertThat(attempt.getScorePercentage()).isEqualByComparingTo("100");
    }

    /** A practice can be left and resumed; only the real test ends when the learner goes. */
    @Test
    void aPracticeIsNeverAbandoned() {
        ExamAttempt practice = ExamAttempt.startPractice(bandScaledPaper(), UUID.randomUUID(),
                java.util.Set.of(UUID.randomUUID()), 5, new BigDecimal("5"), null, NOW);

        assertThat(practice.isAbandoned(NOW.plusSeconds(86_400), java.time.Duration.ofMinutes(2))).isFalse();
    }

    @Test
    void aFullSittingIsAbandonedOnlyOnceTheGraceHasPassedSinceItWasLastSeen() {
        ExamAttempt attempt = ExamAttempt.start(bandScaledPaper(), UUID.randomUUID(), 80, NOW);
        java.time.Duration grace = java.time.Duration.ofMinutes(2);

        assertThat(attempt.isAbandoned(NOW.plusSeconds(119), grace)).isFalse();
        assertThat(attempt.isAbandoned(NOW.plusSeconds(120), grace)).isTrue();

        attempt.touch(NOW.plusSeconds(100));
        assertThat(attempt.isAbandoned(NOW.plusSeconds(219), grace)).isFalse();
        assertThat(attempt.isAbandoned(NOW.plusSeconds(220), grace)).isTrue();
    }

    @Test
    void aWholeHandInIsTakenUntilTheGraceAfterTheClockHasPassed() {
        ExamAttempt attempt = ExamAttempt.start(bandScaledPaper(), UUID.randomUUID(), 80, NOW);
        Instant lastChance = attempt.getExpiresAt().plus(ExamAttempt.HAND_IN_GRACE).minusMillis(1);

        assertThat(attempt.isPastHandIn(lastChance)).isFalse();
        assertThat(attempt.isPastHandIn(lastChance.plusMillis(1))).isTrue();
    }

    @Test
    void takesAnswersOnlyWhileOpenAndBeforeItsClockRunsOut() {
        ExamAttempt attempt = ExamAttempt.start(bandScaledPaper(), UUID.randomUUID(), 80, NOW);

        assertThat(attempt.isAcceptingAnswers(NOW.plusSeconds(7199))).isTrue();
        assertThat(attempt.isAcceptingAnswers(NOW.plusSeconds(7200))).isFalse();
        assertThatThrownBy(() -> attempt.requireAcceptingAnswers(NOW.plusSeconds(7200)))
                .hasFieldOrPropertyWithValue("code", "ATTEMPT_EXPIRED");
    }

    @Test
    void aScoredAttemptTakesNoMoreAnswersAndIsFinal() {
        ExamAttempt attempt = ExamAttempt.start(bandScaledPaper(), UUID.randomUUID(), 80, NOW);
        attempt.requireNotFinalized();

        attempt.score(new BigDecimal("40"), 40, NOW.plusSeconds(600));

        assertThat(attempt.isScored()).isTrue();
        assertThat(attempt.isAcceptingAnswers(NOW.plusSeconds(601))).isFalse();
        assertThatThrownBy(attempt::requireNotFinalized).hasFieldOrPropertyWithValue("code",
                "ATTEMPT_ALREADY_FINALIZED");
    }
}
