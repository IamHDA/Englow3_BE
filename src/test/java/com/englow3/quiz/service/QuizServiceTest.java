package com.englow3.quiz.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import com.englow3.quiz.entity.Quiz;
import com.englow3.quiz.entity.QuizAttemptStatus;
import com.englow3.quiz.entity.QuizCategory;
import com.englow3.quiz.entity.QuizStatus;
import com.englow3.quiz.repository.QuizAttemptRepository;
import com.englow3.quiz.repository.QuizQuestionRepository;
import com.englow3.quiz.repository.QuizRepository;
import com.englow3.quiz.service.impl.QuizServiceImpl;
import com.englow3.user.api.UserDirectory;

class QuizServiceTest {

    private final QuizRepository quizRepo = mock(QuizRepository.class);
    private final QuizQuestionRepository questionRepo = mock(QuizQuestionRepository.class);
    private final QuizAttemptRepository attemptRepo = mock(QuizAttemptRepository.class);
    private final UserDirectory userDirectory = mock(UserDirectory.class);
    private final QuizService service = new QuizServiceImpl(quizRepo, questionRepo, attemptRepo, userDirectory);
    private final PageRequest pageable = PageRequest.of(0, 10);

    @Test
    void findsNothingForACategoryThatDoesNotExist() {
        Page<?> page = service.searchPublished("Grammar", null, pageable);

        assertThat(page.getContent()).isEmpty();
        verifyNoInteractions(quizRepo);
    }

    @Test
    void filtersByTheCategoryItIsGiven() {
        when(quizRepo.searchByStatus(QuizStatus.PUBLISHED, QuizCategory.VOCABULARY, null, pageable))
                .thenReturn(Page.empty(pageable));

        service.searchPublished("VOCABULARY", null, pageable);

        verify(quizRepo).searchByStatus(QuizStatus.PUBLISHED, QuizCategory.VOCABULARY, null, pageable);
    }

    @Test
    void searchesEveryCategoryWhenNoneIsGiven() {
        when(quizRepo.searchByStatus(QuizStatus.PUBLISHED, null, null, pageable)).thenReturn(Page.empty(pageable));

        service.searchPublished(null, null, pageable);

        verify(quizRepo).searchByStatus(QuizStatus.PUBLISHED, null, null, pageable);
    }

    @Test
    void fillsCatalogueStatsInBatchesForTheCurrentLearner() {
        UUID learnerId = UUID.randomUUID();
        Quiz first = publishedQuiz("First");
        Quiz second = publishedQuiz("Second");
        List<UUID> quizIds = List.of(first.getId(), second.getId());
        when(userDirectory.requireCurrentUserId()).thenReturn(learnerId);
        when(quizRepo.searchByStatus(QuizStatus.PUBLISHED, null, null, pageable))
                .thenReturn(new PageImpl<>(List.of(first, second), pageable, 2));
        when(questionRepo.countByQuizIds(quizIds)).thenReturn(Map.of(first.getId(), 100L, second.getId(), 8L));
        when(attemptRepo.findScoredStatsByQuizIds(learnerId, quizIds, QuizAttemptStatus.SCORED))
                .thenReturn(List.<Object[]> of(new Object[] { first.getId(), new BigDecimal("82.50"), 3L }));

        Page<?> result = service.searchPublished(null, null, pageable);

        assertThat(result.getContent()).hasSize(2);
        assertThat(result.getContent()).extracting("bestScorePercent").containsExactly(new BigDecimal("82.50"), null);
        assertThat(result.getContent()).extracting("attemptCount").containsExactly(3, 0);
        assertThat(result.getContent()).extracting("questionCount").containsExactly(100L, 8L);
        verify(questionRepo).countByQuizIds(quizIds);
        verify(attemptRepo).findScoredStatsByQuizIds(learnerId, quizIds, QuizAttemptStatus.SCORED);
    }

    @Test
    void returnsSafePublishedDetailsWithTheSameLearnerStats() {
        UUID learnerId = UUID.randomUUID();
        Quiz quiz = publishedQuiz("Present perfect");
        when(quizRepo.findById(quiz.getId())).thenReturn(java.util.Optional.of(quiz));
        when(userDirectory.requireCurrentUserId()).thenReturn(learnerId);
        when(questionRepo.countByQuizIds(List.of(quiz.getId()))).thenReturn(Map.of(quiz.getId(), 1L));
        when(attemptRepo.findScoredStatsByQuizIds(learnerId, List.of(quiz.getId()), QuizAttemptStatus.SCORED))
                .thenReturn(List.<Object[]> of(new Object[] { quiz.getId(), new BigDecimal("90.00"), 1L }));

        var summary = service.publishedQuiz(quiz.getId());

        assertThat(summary.id()).isEqualTo(quiz.getId());
        assertThat(summary.questionCount()).isEqualTo(1);
        assertThat(summary.bestScorePercent()).isEqualByComparingTo("90.00");
        assertThat(summary.attemptCount()).isEqualTo(1);
    }

    private static Quiz publishedQuiz(String title) {
        Quiz quiz = Quiz.draft("slug-" + UUID.randomUUID(), title, "Description", QuizCategory.GRAMMAR, "B1", 600,
                (short) 70, UUID.randomUUID());
        quiz.publish(1, 1, Instant.now());
        return quiz;
    }
}
