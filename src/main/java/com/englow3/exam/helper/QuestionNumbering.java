package com.englow3.exam.helper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;

public final class QuestionNumbering {

    private QuestionNumbering() {
    }

    public record Slot(UUID questionId, UUID sectionId, int span) {
    }

    public record Numbers(int from, int to) {
    }

    /** Numbers for the questions of a whole paper, in paper order. */
    public static Map<UUID, Numbers> forPaper(List<GradingQuestion> wholePaper, boolean restartEachSection) {
        return assign(wholePaper.stream()
                .map(question -> new Slot(question.id(), question.sectionId(), question.key().numberSpan())).toList(),
                restartEachSection);
    }

    public static Map<UUID, Numbers> assign(List<Slot> slotsInPaperOrder, boolean restartEachSection) {
        Map<UUID, Numbers> numbers = new LinkedHashMap<>();
        int next = 1;
        UUID currentSection = null;
        for (Slot slot : slotsInPaperOrder) {
            if (restartEachSection && currentSection != null && !Objects.equals(currentSection, slot.sectionId())) {
                next = 1;
            }
            currentSection = slot.sectionId();
            int span = Math.max(1, slot.span());
            numbers.put(slot.questionId(), new Numbers(next, next + span - 1));
            next += span;
        }
        return numbers;
    }
}
