package com.englow3.exam.helper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.englow3.exam.entity.QuestionType;
import com.englow3.shared.text.AnswerMatcher;

public record AnswerKey(QuestionType type, BigDecimal maxRawScore, Set<UUID> correctOptionIds,
        List<Accepted> acceptedAnswers) {

    public AnswerKey {
        correctOptionIds = Set.copyOf(correctOptionIds);
        acceptedAnswers = List.copyOf(acceptedAnswers);
    }

    public record Accepted(String text, boolean caseSensitive) {
    }

    public record Grade(boolean correct, BigDecimal awarded) {
        static Grade none() {
            return new Grade(false, BigDecimal.ZERO);
        }
    }

    public int choiceLimit() {
        return type == QuestionType.MULTIPLE_CHOICE ? correctOptionIds.size() : 1;
    }

    public int numberSpan() {
        return type == QuestionType.MULTIPLE_CHOICE ? Math.max(1, correctOptionIds.size()) : 1;
    }

    public Grade grade(Set<UUID> selectedOptionIds, String textAnswer) {
        return switch (type) {
            case SINGLE_CHOICE,
                    MATCHING -> !correctOptionIds.isEmpty() && selectedOptionIds.equals(correctOptionIds)
                            ? new Grade(true, maxRawScore)
                            : Grade.none();
            case MULTIPLE_CHOICE -> gradeChoices(selectedOptionIds);
            case TEXT_ENTRY -> accepts(textAnswer) ? new Grade(true, maxRawScore) : Grade.none();
            case WRITTEN_RESPONSE, SPOKEN_RESPONSE -> throw new IllegalStateException(
                    "A %s question is graded by criteria, not by an answer key".formatted(type));
        };
    }

    private Grade gradeChoices(Set<UUID> selected) {
        if (correctOptionIds.isEmpty() || selected.size() > correctOptionIds.size()) {
            return Grade.none();
        }
        long hits = selected.stream().filter(correctOptionIds::contains).count();
        if (hits == 0) {
            return Grade.none();
        }
        BigDecimal awarded = maxRawScore.multiply(BigDecimal.valueOf(hits))
                .divide(BigDecimal.valueOf(correctOptionIds.size()), 2, RoundingMode.HALF_UP);
        return new Grade(hits == correctOptionIds.size(), awarded);
    }

    private boolean accepts(String textAnswer) {
        String given = normalize(textAnswer);
        if (given.isEmpty()) {
            return false;
        }
        return acceptedAnswers.stream()
                .anyMatch(accepted -> accepted.caseSensitive() ? normalize(accepted.text()).equals(given)
                        : AnswerMatcher.matches(accepted.text(), given));
    }

    static String normalize(String text) {
        return text == null ? "" : text.strip().replaceAll("\\s+", " ");
    }
}
