package com.englow3.quiz.service.impl;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.quiz.dto.result.QuizSummaryResult;
import com.englow3.quiz.entity.Quiz;
import com.englow3.quiz.entity.QuizAttemptStatus;
import com.englow3.quiz.entity.QuizCategory;
import com.englow3.quiz.entity.QuizStatus;
import com.englow3.quiz.repository.QuizAttemptRepository;
import com.englow3.quiz.repository.QuizQuestionRepository;
import com.englow3.quiz.repository.QuizRepository;
import com.englow3.quiz.service.QuizService;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class QuizServiceImpl implements QuizService {

    private final QuizRepository quizRepo;
    private final QuizQuestionRepository questionRepo;
    private final QuizAttemptRepository attemptRepo;
    private final UserDirectory userDirectory;

    @Transactional(readOnly = true)
    public Page<QuizSummaryResult> searchPublished(String category, String title, Pageable pageable) {
        // A category that does not exist matches nothing, as it did when categories were free text.
        var parsedCategory = QuizCategory.parse(category);
        if (category != null && parsedCategory.isEmpty()) {
            return Page.empty(pageable);
        }
        Page<Quiz> page = quizRepo.searchByStatus(QuizStatus.PUBLISHED, parsedCategory.orElse(null), title, pageable);
        List<QuizSummaryResult> summaries = summaries(page.getContent(), userDirectory.requireCurrentUserId());
        Map<UUID, QuizSummaryResult> byQuizId = summaries.stream()
                .collect(Collectors.toMap(QuizSummaryResult::id, Function.identity()));
        return page.map(quiz -> byQuizId.get(quiz.getId()));
    }

    @Transactional(readOnly = true)
    public QuizSummaryResult publishedQuiz(UUID quizId) {
        Quiz quiz = quizRepo.findById(quizId).filter(found -> found.getStatus() == QuizStatus.PUBLISHED).orElseThrow(
                () -> new NotFoundException("QUIZ_NOT_FOUND", "No published quiz with id %s".formatted(quizId)));
        return summaries(List.of(quiz), userDirectory.requireCurrentUserId()).getFirst();
    }

    private List<QuizSummaryResult> summaries(Collection<Quiz> quizzes, UUID userId) {
        List<UUID> quizIds = quizzes.stream().map(Quiz::getId).toList();
        if (quizIds.isEmpty()) {
            return List.of();
        }
        Map<UUID, Long> questionCounts = questionRepo.countByQuizIds(quizIds);
        Map<UUID, LearnerStats> learnerStats = attemptRepo
                .findScoredStatsByQuizIds(userId, quizIds, QuizAttemptStatus.SCORED).stream()
                .collect(Collectors.toMap(row -> (UUID) row[0],
                        row -> new LearnerStats((BigDecimal) row[1], Math.toIntExact((Long) row[2]))));

        return quizzes.stream().map(quiz -> {
            LearnerStats stats = learnerStats.getOrDefault(quiz.getId(), LearnerStats.NONE);
            return QuizSummaryResult.of(quiz, questionCounts.getOrDefault(quiz.getId(), 0L), stats.bestScorePercent(),
                    stats.attemptCount());
        }).toList();
    }

    private record LearnerStats(BigDecimal bestScorePercent, int attemptCount) {
        private static final LearnerStats NONE = new LearnerStats(null, 0);
    }
}
