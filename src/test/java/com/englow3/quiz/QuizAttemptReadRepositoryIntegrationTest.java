package com.englow3.quiz;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;

import com.englow3.quiz.entity.QuizAttemptStatus;
import com.englow3.quiz.repository.QuizAttemptRepository;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;

class QuizAttemptReadRepositoryIntegrationTest extends PostgresIntegrationTest {

    private static final Instant FIRST_SUBMISSION = Instant.parse("2026-01-01T10:00:00Z");

    @Autowired
    private QuizAttemptRepository attemptRepo;

    @Autowired
    private org.springframework.jdbc.core.simple.JdbcClient jdbc;

    @Test
    void aggregatesOnlyThisLearnersScoredAttemptsAndPagesThemNewestFirst() {
        LearnerFixture fixture = new LearnerFixture(jdbc);
        UUID learnerId = fixture.learner();
        UUID otherLearnerId = fixture.learner();
        UUID quizId = fixture.publishedQuiz("History " + UUID.randomUUID(), fixture.learner());
        UUID anotherQuizId = fixture.publishedQuiz("Other " + UUID.randomUUID(), fixture.learner());
        fixture.quizAttempt(learnerId, quizId, 70, false, FIRST_SUBMISSION);
        fixture.quizAttempt(learnerId, quizId, 90, true, FIRST_SUBMISSION.plusSeconds(60));
        fixture.quizAttempt(learnerId, quizId, null, false, null);
        fixture.quizAttempt(otherLearnerId, quizId, 100, true, FIRST_SUBMISSION.plusSeconds(120));
        fixture.quizAttempt(learnerId, anotherQuizId, 55, false, FIRST_SUBMISSION.plusSeconds(180));

        Map<UUID, Object[]> byQuizId = attemptRepo
                .findScoredStatsByQuizIds(learnerId, List.of(quizId, anotherQuizId), QuizAttemptStatus.SCORED).stream()
                .collect(Collectors.toMap(row -> (UUID) row[0], row -> row));
        var history = attemptRepo.findByQuizIdAndUserIdAndStatusOrderBySubmittedAtDescIdDesc(quizId, learnerId,
                QuizAttemptStatus.SCORED, PageRequest.of(0, 10));
        var anotherLearnersHistory = attemptRepo.findByQuizIdAndUserIdAndStatusOrderBySubmittedAtDescIdDesc(quizId,
                otherLearnerId, QuizAttemptStatus.SCORED, PageRequest.of(0, 10));

        assertThat(byQuizId).containsOnlyKeys(quizId, anotherQuizId);
        assertThat(byQuizId.get(quizId)[1]).isEqualTo(new java.math.BigDecimal("90.00"));
        assertThat(byQuizId.get(quizId)[2]).isEqualTo(2L);
        assertThat(byQuizId.get(anotherQuizId)[1]).isEqualTo(new java.math.BigDecimal("55.00"));
        assertThat(byQuizId.get(anotherQuizId)[2]).isEqualTo(1L);
        assertThat(history.getContent()).extracting("scorePercentage")
                .containsExactly(new java.math.BigDecimal("90.00"), new java.math.BigDecimal("70.00"));
        assertThat(anotherLearnersHistory.getContent()).hasSize(1);
    }
}
