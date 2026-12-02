package com.englow3.quiz.controller;

import com.englow3.quiz.entity.QuizCategory;

import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.englow3.config.SecurityConfig;
import com.englow3.quiz.dto.result.QuizAttemptHistoryResult;
import com.englow3.quiz.dto.result.QuizAttemptResult;
import com.englow3.quiz.dto.result.QuizSummaryResult;
import com.englow3.quiz.entity.Quiz;
import com.englow3.quiz.entity.QuizAttempt;
import com.englow3.quiz.service.QuizAttemptService;
import com.englow3.quiz.service.QuizService;

/**
 * Starting a quiz twice at once. Both requests find nothing open and both insert; the partial unique index lets one
 * through and the other used to answer 409 DATA_CONFLICT. It now asks again and is handed the attempt that won.
 */
@WebMvcTest(controllers = QuizController.class, properties = {
        "SUPABASE_ISSUER_URI=https://issuer.example.test/auth/v1",
        "SUPABASE_JWKS_URI=https://issuer.example.test/auth/v1/.well-known/jwks.json" })
@Import(SecurityConfig.class)
class QuizControllerTest {
    @MockitoBean
    private com.englow3.user.api.UserDirectory userDirectory;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private QuizService quizService;

    @MockitoBean
    private QuizAttemptService quizAttemptService;

    @Test
    void handsTheLoserOfADoubleStartTheAttemptThatWon() throws Exception {
        Quiz quiz = Quiz.draft("tenses", "Tenses", "", QuizCategory.GRAMMAR, "B1", 600, (short) 60, UUID.randomUUID());
        quiz.publish(1, 1, Instant.now());
        QuizAttempt winner = QuizAttempt.start(quiz, UUID.randomUUID(), 1, BigDecimal.ONE, Instant.now());
        when(quizAttemptService.start(quiz.getId()))
                .thenThrow(new DataIntegrityViolationException("uq_quiz_attempts_one_active"))
                .thenReturn(QuizAttemptResult.started(winner, quiz.getTitle(), true));

        mockMvc.perform(post("/api/quizzes/{id}/attempts", quiz.getId())
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_LEARNER")))).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(winner.getId().toString()));

        verify(quizAttemptService, times(2)).start(quiz.getId());
    }

    @Test
    void returnsSafeQuizSummaryDetails() throws Exception {
        UUID quizId = UUID.randomUUID();
        when(quizService.publishedQuiz(quizId)).thenReturn(new QuizSummaryResult(quizId, "grammar-basics",
                "Grammar basics", "A short quiz", "GRAMMAR", "A2", 600, (short) 70, 100, new BigDecimal("82.50"), 2));

        mockMvc.perform(
                get("/api/quizzes/{id}", quizId).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_LEARNER"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.questionCount").value(100))
                .andExpect(jsonPath("$.bestScorePercent").value(82.5)).andExpect(jsonPath("$.attemptCount").value(2));
    }

    @Test
    void returnsOnlyCompactAttemptHistoryRows() throws Exception {
        UUID quizId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        when(quizAttemptService.historyForQuiz(org.mockito.ArgumentMatchers.eq(quizId),
                org.mockito.ArgumentMatchers.any(Pageable.class)))
                        .thenAnswer(invocation -> new PageImpl<>(
                                java.util.List.of(new QuizAttemptHistoryResult(attemptId, quizId, Instant.now(),
                                        Instant.now(), new BigDecimal("75.00"), 3, 4, true)),
                                invocation.getArgument(1), 1));

        mockMvc.perform(get("/api/quizzes/{id}/attempts", quizId).param("page", "0").param("size", "10")
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_LEARNER")))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(attemptId.toString()))
                .andExpect(jsonPath("$.items[0].scorePercentage").value(75.0))
                .andExpect(jsonPath("$.items[0].correctAnswerCount").value(3))
                .andExpect(jsonPath("$.items[0].reviews").doesNotExist());
    }
}
