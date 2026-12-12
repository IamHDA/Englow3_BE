package com.englow3.exam.dto.projection;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.englow3.exam.entity.DifficultyLevel;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.entity.SkillType;

public record LearnerExamPaperProjection(Exam exam, List<Section> sections) {

    public record Section(UUID id, SectionType sectionType, int orderNo, BigDecimal maxRawScore,
            boolean scoredByCriteria, Integer timeLimitSeconds, List<Part> parts) {
    }

    public record Part(UUID id, int orderNo, String title, String instruction, String content, String audioObjectKey,
            String imageObjectKey, List<QuestionSet> questionSets) {
    }

    public record QuestionSet(UUID id, String title, String instruction, int orderNo, String content,
            String audioObjectKey, String imageObjectKey, List<Question> questions, List<SetOption> setOptions) {
    }

    public record SetOption(UUID id, String label, String content, int orderNo) {
    }

    /**
     * {@code correctOptionCount} is how many of the options are right, never which: it gives the question its choice
     * limit and its span of question numbers, which the paper shows anyway.
     */
    public record Question(UUID id, QuestionType questionType, String content, DifficultyLevel difficultyLevel,
            SkillType skillType, String questionCategory, int orderNo, BigDecimal maxRawScore, List<Option> options,
            int correctOptionCount, ResponseTaskType taskType) {
    }

    public record Option(UUID id, String content, int orderNo) {
    }
}
