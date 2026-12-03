package com.englow3.exam.helper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.entity.AttemptAnswer;
import com.englow3.exam.entity.AttemptAnswerOption;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.shared.error.BadRequestException;

/**
 * Checks a learner's submitted answers against the questions they were given and grades them with each question's
 * {@link AnswerKey}. Shared by the submit of a whole single sitting and the submit of one section, so both agree on
 * what an answer is worth. A written or spoken answer is checked here but never graded here: it is marked by
 * {@code grading}.
 */
public final class SubmissionGrader {

    /** What a gap-fill or short answer may hold; an essay is far longer. */
    private static final int MAX_TEXT_ENTRY_LENGTH = 200;

    private SubmissionGrader() {
    }

    /** The graded answers ready to store, with the points they add up to. */
    public record Graded(List<AttemptAnswer> answers, List<AttemptAnswerOption> options, BigDecimal rawScore,
            int correctCount) {
    }

    public static void validate(List<SubmittedAnswer> submittedAnswers, Map<UUID, GradingQuestion> questionById) {
        Set<UUID> submittedQuestionIds = new HashSet<>();
        for (SubmittedAnswer answer : submittedAnswers) {
            if (!submittedQuestionIds.add(answer.questionId())) {
                throw new BadRequestException("DUPLICATE_QUESTION_ANSWER",
                        "Question %s was submitted more than once".formatted(answer.questionId()));
            }
            GradingQuestion question = questionById.get(answer.questionId());
            if (question == null) {
                throw new BadRequestException("QUESTION_NOT_IN_EXAM",
                        "Question %s does not belong to this exam".formatted(answer.questionId()));
            }
            if (answer.audioUploadId() != null && (question.questionType() != QuestionType.SPOKEN_RESPONSE
                    || !answer.audioUploadId().equals(question.id()))) {
                throw new BadRequestException("AUDIO_UPLOAD_INVALID",
                        "A recording is the question's own id, on a spoken question only (question %s)"
                                .formatted(answer.questionId()));
            }
            Set<UUID> selected = new HashSet<>(answer.selectedOptionIds());
            if (selected.size() != answer.selectedOptionIds().size()) {
                throw new BadRequestException("DUPLICATE_SELECTED_OPTION",
                        "An option was selected more than once for question %s".formatted(answer.questionId()));
            }
            Set<UUID> allowed = question.options().stream().map(option -> option.id()).collect(Collectors.toSet());
            if (!allowed.containsAll(selected)) {
                throw new BadRequestException("OPTION_NOT_IN_QUESTION",
                        "A selected option does not belong to question %s".formatted(answer.questionId()));
            }
            QuestionType type = question.questionType();
            if (type == QuestionType.TEXT_ENTRY && answer.textAnswer() != null
                    && answer.textAnswer().length() > MAX_TEXT_ENTRY_LENGTH) {
                throw new BadRequestException("TEXT_ANSWER_TOO_LONG",
                        "The answer to question %s is at most %d characters".formatted(answer.questionId(),
                                MAX_TEXT_ENTRY_LENGTH));
            }
            if (type == QuestionType.TEXT_ENTRY || type == QuestionType.WRITTEN_RESPONSE) {
                continue;
            }
            if (answer.textAnswer() != null && !answer.textAnswer().isBlank()) {
                throw new BadRequestException("TEXT_ANSWER_NOT_ACCEPTED",
                        "Question %s is answered by choosing options, not by typing".formatted(answer.questionId()));
            }
            int limit = question.key().choiceLimit();
            if (selected.size() > Math.max(1, limit)) {
                throw new BadRequestException("TOO_MANY_SELECTED_OPTIONS",
                        "Question %s accepts at most %d option(s)".formatted(answer.questionId(), Math.max(1, limit)));
            }
        }
    }

    /** Answers already passed {@link #validate} against the same questions. */
    public static Graded grade(UUID attemptId, List<SubmittedAnswer> submittedAnswers,
            Map<UUID, GradingQuestion> questionById, Instant now) {
        BigDecimal rawScore = BigDecimal.ZERO;
        int correctCount = 0;
        List<AttemptAnswer> answers = new ArrayList<>();
        List<AttemptAnswerOption> options = new ArrayList<>();

        for (SubmittedAnswer submitted : submittedAnswers) {
            GradingQuestion question = questionById.get(submitted.questionId());
            if (question.questionType().isProductive()) {
                throw new BadRequestException("RESPONSE_NOT_ACCEPTED_HERE",
                        "Written and spoken answers are handed in with their section of an attempt with a submission window");
            }
            String text = question.questionType() == QuestionType.TEXT_ENTRY ? blankToNull(submitted.textAnswer())
                    : null;
            AnswerKey.Grade grade = question.key().grade(new HashSet<>(submitted.selectedOptionIds()), text);
            rawScore = rawScore.add(grade.awarded());
            if (grade.correct()) {
                correctCount++;
            }

            AttemptAnswer answer = AttemptAnswer.graded(attemptId, question.id(), text, grade.correct(),
                    grade.awarded(), now);
            answers.add(answer);
            boolean fromSet = question.questionType() == QuestionType.MATCHING;
            submitted.selectedOptionIds().forEach(
                    optionId -> options.add(fromSet ? AttemptAnswerOption.selectedFromSet(answer.getId(), optionId)
                            : AttemptAnswerOption.selected(answer.getId(), optionId)));
        }
        return new Graded(answers, options, rawScore, correctCount);
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
    }
}
