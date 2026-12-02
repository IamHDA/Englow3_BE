package com.englow3.quiz.service;

import com.englow3.quiz.entity.QuizCategory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import com.englow3.quiz.dto.command.SubmitQuizAttemptCommand.SubmittedAnswer;
import com.englow3.quiz.dto.command.SubmitQuizAttemptCommand;
import com.englow3.quiz.dto.result.QuizAttemptResult;
import com.englow3.quiz.dto.result.QuizPaperResult;
import com.englow3.quiz.entity.Quiz;
import com.englow3.quiz.entity.QuizAttempt;
import com.englow3.quiz.entity.QuizAttemptAnswer;
import com.englow3.quiz.entity.QuizAttemptStatus;
import com.englow3.quiz.entity.QuizQuestion;
import com.englow3.quiz.entity.QuizQuestionOption;
import com.englow3.quiz.entity.QuizQuestionPair;
import com.englow3.quiz.entity.QuizQuestionToken;
import com.englow3.quiz.entity.QuizQuestionType;
import com.englow3.quiz.entity.QuizTokenRole;
import com.englow3.quiz.repository.QuizAttemptAnswerRepository;
import com.englow3.quiz.repository.QuizAttemptRepository;
import com.englow3.quiz.repository.QuizQuestionOptionRepository;
import com.englow3.quiz.repository.QuizQuestionPairRepository;
import com.englow3.quiz.repository.QuizQuestionRepository;
import com.englow3.quiz.repository.QuizQuestionTokenRepository;
import com.englow3.quiz.repository.QuizRepository;
import com.englow3.quiz.service.impl.QuizAttemptServiceImpl;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.UserDirectory;

class QuizAttemptServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-26T10:00:00Z"), ZoneOffset.UTC);

    private final QuizRepository quizRepo = mock(QuizRepository.class);
    private final QuizQuestionRepository questionRepo = mock(QuizQuestionRepository.class);
    private final QuizQuestionOptionRepository optionRepo = mock(QuizQuestionOptionRepository.class);
    private final QuizQuestionTokenRepository tokenRepo = mock(QuizQuestionTokenRepository.class);
    private final QuizQuestionPairRepository pairRepo = mock(QuizQuestionPairRepository.class);
    private final QuizAttemptRepository attemptRepo = mock(QuizAttemptRepository.class);
    private final QuizAttemptAnswerRepository attemptAnswerRepo = mock(QuizAttemptAnswerRepository.class);
    private final UserDirectory userDirectory = mock(UserDirectory.class);

    private final QuizAttemptService service = new QuizAttemptServiceImpl(quizRepo, questionRepo, optionRepo, tokenRepo,
            pairRepo, attemptRepo, attemptAnswerRepo, userDirectory, CLOCK);

    private final UUID userId = UUID.randomUUID();
    private Quiz quiz;
    private QuizQuestion choice;
    private QuizQuestionOption right;
    private QuizQuestionOption wrong;

    @BeforeEach
    void setUp() {
        quiz = Quiz.draft("present-perfect", "Present perfect", "", QuizCategory.GRAMMAR, "B1", 600, (short) 60,
                UUID.randomUUID());
        quiz.publish(1, 2, Instant.now());

        choice = QuizQuestion.of(quiz.getId(), 1, QuizQuestionType.MULTIPLE_CHOICE, "Pick one", "She ___ here.",
                (short) 2, "Present perfect for unfinished time.", null, null, null, null);
        right = QuizQuestionOption.of(choice.getId(), 1, "A", "has been", true);
        wrong = QuizQuestionOption.of(choice.getId(), 2, "B", "have been", false);

        when(userDirectory.requireCurrentUserId()).thenReturn(userId);
        when(quizRepo.findById(quiz.getId())).thenReturn(Optional.of(quiz));
        when(questionRepo.findByQuizIdOrderByOrderNo(quiz.getId())).thenReturn(List.of(choice));
        when(optionRepo.findByQuizQuestionIdInOrderByOrderNo(anyCollection())).thenReturn(List.of(right, wrong));
        when(tokenRepo.findByQuizQuestionIdInOrderByOrderNo(anyCollection())).thenReturn(List.of());
        when(pairRepo.findByQuizQuestionIdInOrderByOrderNo(anyCollection())).thenReturn(List.of());
        when(attemptRepo.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    private QuizAttempt liveAttempt() {
        QuizAttempt attempt = QuizAttempt.start(quiz, userId, 1, new BigDecimal("2"), Instant.now());
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
        return attempt;
    }

    @Nested
    class DeliveringThePaper {

        @Test
        void carriesNoCorrectnessFlagOnAnOption() {
            QuizPaperResult paper = service.paperForAttempt(liveAttempt().getId());

            assertThat(paper.questions()).singleElement().satisfies(question -> {
                assertThat(question.options()).extracting("label").containsExactly("A", "B");
                assertThat(question.options().get(0).getClass().getRecordComponents())
                        .extracting(java.lang.reflect.RecordComponent::getName)
                        .containsExactly("id", "orderNo", "label", "content");
            });
        }

        @Test
        void refusesAnAttemptThatIsNotTheCallersOwn() {
            QuizAttempt someoneElses = QuizAttempt.start(quiz, UUID.randomUUID(), 1, BigDecimal.ONE, Instant.now());
            when(attemptRepo.findById(someoneElses.getId())).thenReturn(Optional.of(someoneElses));

            assertThatThrownBy(() -> service.paperForAttempt(someoneElses.getId()))
                    .isInstanceOf(NotFoundException.class)
                    .hasFieldOrPropertyWithValue("code", "QUIZ_ATTEMPT_NOT_FOUND");
        }
    }

    @Nested
    class MatchingQuestions {

        private QuizQuestion matching;

        @BeforeEach
        void useAMatchingQuestion() {
            matching = QuizQuestion.of(quiz.getId(), 1, QuizQuestionType.MATCHING, "Join them", "Match the clauses",
                    (short) 2, "", null, null, null, null);
            when(questionRepo.findByQuizIdOrderByOrderNo(quiz.getId())).thenReturn(List.of(matching));
            when(optionRepo.findByQuizQuestionIdInOrderByOrderNo(anyCollection())).thenReturn(List.of());
            when(pairRepo.findByQuizQuestionIdInOrderByOrderNo(anyCollection()))
                    .thenReturn(List.of(QuizQuestionPair.of(matching.getId(), 1, "We stayed in", "because it rained"),
                            QuizQuestionPair.of(matching.getId(), 2, "The film ended", "so we left"),
                            QuizQuestionPair.of(matching.getId(), 3, "He was tired", "but he kept going")));
        }

        @Test
        void showsTheSameArrangementOnEveryLoadOfOneAttempt() {
            UUID attemptId = liveAttempt().getId();

            List<String> first = service.paperForAttempt(attemptId).questions().get(0).rightTexts();
            List<String> second = service.paperForAttempt(attemptId).questions().get(0).rightTexts();

            assertThat(first).isEqualTo(second);
        }

        @Test
        void keepsEveryRightHalfWhileShuffling() {
            List<String> rights = service.paperForAttempt(liveAttempt().getId()).questions().get(0).rightTexts();

            assertThat(rights).containsExactlyInAnyOrder("because it rained", "so we left", "but he kept going");
        }

        @Test
        void leavesTheLeftColumnInOrder() {
            List<String> lefts = service.paperForAttempt(liveAttempt().getId()).questions().get(0).leftTexts();

            assertThat(lefts).containsExactly("We stayed in", "The film ended", "He was tired");
        }
    }

    @Nested
    class DealingTiles {

        /** The paper only shows tiles; a reorder authored without scrambled words had nothing to arrange. */
        @Test
        void dealsTheAnswersWordsWhenNoScrambledWordsWereGiven() {
            QuizQuestion reorder = QuizQuestion.of(quiz.getId(), 1, QuizQuestionType.REORDER, "Order them",
                    "Make a sentence", (short) 1, "", null, null, null, null);
            when(questionRepo.findByQuizIdOrderByOrderNo(quiz.getId())).thenReturn(List.of(reorder));
            when(optionRepo.findByQuizQuestionIdInOrderByOrderNo(anyCollection())).thenReturn(List.of());
            when(tokenRepo.findByQuizQuestionIdInOrderByOrderNo(anyCollection()))
                    .thenReturn(List.of(QuizQuestionToken.of(reorder.getId(), QuizTokenRole.CORRECT_ORDER, 1, "She"),
                            QuizQuestionToken.of(reorder.getId(), QuizTokenRole.CORRECT_ORDER, 2, "has"),
                            QuizQuestionToken.of(reorder.getId(), QuizTokenRole.CORRECT_ORDER, 3, "left")));

            List<String> tiles = service.paperForAttempt(liveAttempt().getId()).questions().get(0).scrambledWords();

            assertThat(tiles).containsExactlyInAnyOrder("She", "has", "left");
            assertThat(tiles).isNotEqualTo(List.of("She", "has", "left"));
        }
    }

    @Nested
    class Submitting {

        @Test
        void scoresACorrectAnswerAndMarksThePass() {
            QuizAttempt attempt = liveAttempt();

            QuizAttemptResult result = service.submit(new SubmitQuizAttemptCommand(attempt.getId(),
                    List.of(new SubmittedAnswer(choice.getId(), right.getId().toString()))));

            assertThat(result.score()).isEqualByComparingTo("2");
            assertThat(result.correctAnswerCount()).isEqualTo(1);
            assertThat(result.passed()).isTrue();
        }

        @Test
        void marksAQuestionThatWasNeverAnsweredAsWrong() {
            QuizAttempt attempt = liveAttempt();

            QuizAttemptResult result = service.submit(new SubmitQuizAttemptCommand(attempt.getId(), List.of()));

            assertThat(result.score()).isEqualByComparingTo("0");
            assertThat(result.correctAnswerCount()).isZero();
            assertThat(result.passed()).isFalse();
            assertThat(result.reviews()).singleElement().satisfies(review -> assertThat(review.correct()).isFalse());
        }

        /** A null response is a skipped question - it used to be a NullPointerException and a 500. */
        @Test
        void marksANullResponseAsUnansweredRatherThanFailing() {
            QuizAttempt attempt = liveAttempt();

            QuizAttemptResult result = service.submit(
                    new SubmitQuizAttemptCommand(attempt.getId(), List.of(new SubmittedAnswer(choice.getId(), null))));

            assertThat(result.correctAnswerCount()).isZero();
            assertThat(result.reviews()).singleElement().satisfies(review -> assertThat(review.correct()).isFalse());
        }

        /** The paper sends itself at the deadline; the request arriving a moment later must not lose every answer. */
        @Test
        void takesThePaperTheClockSentJustAfterTheDeadlineAndDatesItToTheDeadline() {
            QuizAttempt attempt = attemptStartedSecondsAgo(600 + 10);

            QuizAttemptResult result = service.submit(new SubmitQuizAttemptCommand(attempt.getId(),
                    List.of(new SubmittedAnswer(choice.getId(), right.getId().toString()))));

            assertThat(result.score()).isEqualByComparingTo("2");
            assertThat(attempt.getSubmittedAt()).isEqualTo(attempt.getExpiresAt());
        }

        @Test
        void refusesAPaperSentLongAfterTheDeadline() {
            QuizAttempt attempt = attemptStartedSecondsAgo(600 + 120);

            assertThatThrownBy(() -> service.submit(new SubmitQuizAttemptCommand(attempt.getId(), List.of())))
                    .isInstanceOf(ConflictException.class).hasFieldOrPropertyWithValue("code", "QUIZ_ATTEMPT_EXPIRED");
            verify(attemptAnswerRepo, never()).saveAll(any());
        }

        private QuizAttempt attemptStartedSecondsAgo(long seconds) {
            QuizAttempt attempt = QuizAttempt.start(quiz, userId, 1, new BigDecimal("2"),
                    CLOCK.instant().minusSeconds(seconds));
            when(attemptRepo.findByIdForUpdate(attempt.getId())).thenReturn(Optional.of(attempt));
            return attempt;
        }

        /** The review shows the option the learner picked, not the uuid they sent. */
        @Test
        void reportsTheChosenOptionInWordsOnTheReview() {
            QuizAttempt attempt = liveAttempt();

            QuizAttemptResult result = service.submit(new SubmitQuizAttemptCommand(attempt.getId(),
                    List.of(new SubmittedAnswer(choice.getId(), wrong.getId().toString()))));

            assertThat(result.reviews()).singleElement().satisfies(review -> {
                assertThat(review.userAnswerText()).isEqualTo("B. have been");
                assertThat(review.correctAnswerText()).isEqualTo("A. has been");
            });
        }

        @Test
        void returnsTheStoredScoreForARepeatedSubmitWithoutSavingAnswersAgain() {
            QuizAttempt attempt = liveAttempt();
            SubmitQuizAttemptCommand originalCommand = new SubmitQuizAttemptCommand(attempt.getId(),
                    List.of(new SubmittedAnswer(choice.getId(), right.getId().toString())));
            QuizAttemptResult original = service.submit(originalCommand);
            when(attemptAnswerRepo.findByQuizAttemptId(attempt.getId())).thenReturn(List.of(QuizAttemptAnswer
                    .graded(attempt.getId(), choice.getId(), right.getId().toString(), true, new BigDecimal("2"))));

            QuizAttemptResult repeated = service.submit(new SubmitQuizAttemptCommand(attempt.getId(),
                    List.of(new SubmittedAnswer(choice.getId(), wrong.getId().toString()))));

            assertThat(repeated).isEqualTo(original);
            verify(attemptAnswerRepo, times(1)).saveAll(any());
        }
    }

    @Nested
    class ReadingAResult {

        /** Archiving retires a quiz from the catalogue; it must not take away the results of those who sat it. */
        @Test
        void stillShowsAResultAfterTheQuizIsArchived() {
            QuizAttempt attempt = liveAttempt();
            service.submit(new SubmitQuizAttemptCommand(attempt.getId(),
                    List.of(new SubmittedAnswer(choice.getId(), right.getId().toString()))));
            quiz.archive();

            QuizAttemptResult result = service.result(attempt.getId());

            assertThat(result.score()).isEqualByComparingTo("2");
        }

        @Test
        void pagesOnlyThisLearnersScoredAttemptsWithStableOrderAndABoundedSize() {
            UUID quizId = UUID.randomUUID();
            when(attemptRepo.findByQuizIdAndUserIdAndStatusOrderBySubmittedAtDescIdDesc(eq(quizId), eq(userId),
                    eq(QuizAttemptStatus.SCORED), any(Pageable.class)))
                            .thenAnswer(invocation -> Page.empty(invocation.getArgument(3)));

            service.historyForQuiz(quizId, PageRequest.of(1, 500, Sort.by("id")));

            var pageableCaptor = org.mockito.ArgumentCaptor.forClass(Pageable.class);
            verify(attemptRepo).findByQuizIdAndUserIdAndStatusOrderBySubmittedAtDescIdDesc(eq(quizId), eq(userId),
                    eq(QuizAttemptStatus.SCORED), pageableCaptor.capture());
            assertThat(pageableCaptor.getValue().getPageNumber()).isEqualTo(1);
            assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(50);
            assertThat(pageableCaptor.getValue().getSort().toList()).extracting(Sort.Order::getProperty)
                    .containsExactly("submittedAt", "id");
            assertThat(pageableCaptor.getValue().getSort().toList()).extracting(Sort.Order::getDirection)
                    .containsOnly(Sort.Direction.DESC);
        }
    }
}
