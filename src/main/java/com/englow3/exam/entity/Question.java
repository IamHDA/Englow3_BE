package com.englow3.exam.entity;

import java.math.BigDecimal;
import java.util.UUID;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "questions")
@Getter
public class Question extends BasePersistedEntity {

    @Column(name = "question_set_id", nullable = false)
    private UUID questionSetId;

    @Enumerated(EnumType.STRING)
    @Column(name = "question_type", nullable = false)
    private QuestionType questionType;

    @Column(nullable = false)
    private String content;

    @Enumerated(EnumType.STRING)
    @Column(name = "difficulty_level", nullable = false)
    private DifficultyLevel difficultyLevel;

    @Enumerated(EnumType.STRING)
    @Column(name = "skill_type", nullable = false)
    private SkillType skillType;

    @Column(name = "question_category")
    private String questionCategory;

    @Column(name = "order_no", nullable = false)
    private int orderNo;

    @Column(name = "max_raw_score", nullable = false)
    private BigDecimal maxRawScore;

    private String explanation;

    @Column(name = "source_question_id")
    private UUID sourceQuestionId;

    @Column(name = "rubric_notes")
    private String rubricNotes;

    @Column(name = "sample_answer")
    private String sampleAnswer;

    @Column(name = "minimum_words")
    private Integer minimumWords;

    @Enumerated(EnumType.STRING)
    @Column(name = "task_type")
    private ResponseTaskType taskType;

    protected Question() {
    }

    public static Question create(UUID questionSetId, QuestionType questionType, String content,
            DifficultyLevel difficultyLevel, SkillType skillType, String questionCategory, int orderNo,
            BigDecimal maxRawScore, String explanation, UUID sourceQuestionId, String rubricNotes, String sampleAnswer,
            Integer minimumWords, ResponseTaskType taskType) {
        // ------------- [1]. Fields only a written or spoken response question may carry -------------
        requireFieldsFit(questionType, rubricNotes, sampleAnswer, minimumWords, taskType);

        // ------------- [2]. Build the question -------------
        Question question = new Question();
        question.id = UUID.randomUUID();
        question.questionSetId = questionSetId;
        question.questionType = questionType;
        question.content = content;
        question.difficultyLevel = difficultyLevel;
        question.skillType = skillType;
        question.questionCategory = questionCategory;
        question.orderNo = orderNo;
        question.maxRawScore = maxRawScore;
        question.explanation = explanation;
        question.sourceQuestionId = sourceQuestionId;
        question.rubricNotes = rubricNotes;
        question.sampleAnswer = sampleAnswer;
        question.minimumWords = minimumWords;
        question.taskType = taskType;
        return question;
    }

    /**
     * Rubric notes, a sample answer, a minimum word count and a task type belong only to the question types that use
     * them. Run on its own to check a question's fields before any row is written.
     */
    public static void requireFieldsFit(QuestionType questionType, String rubricNotes, String sampleAnswer,
            Integer minimumWords, ResponseTaskType taskType) {
        if (!questionType.isProductive() && (rubricNotes != null || sampleAnswer != null || minimumWords != null)) {
            throw new BadRequestException("QUESTION_PRODUCTIVE_FIELDS_NOT_ALLOWED",
                    "Rubric notes, a sample answer and a minimum word count belong only to a written or spoken response question");
        }
        if (minimumWords != null && questionType != QuestionType.WRITTEN_RESPONSE) {
            throw new BadRequestException("QUESTION_MINIMUM_WORDS_NOT_ALLOWED",
                    "Only a written response question has a minimum word count");
        }
        if (minimumWords != null && (minimumWords < 1 || minimumWords > 1000)) {
            throw new BadRequestException("QUESTION_MINIMUM_WORDS_INVALID",
                    "The minimum word count must be between 1 and 1000");
        }
        if (!questionType.isProductive() && taskType != null) {
            throw new BadRequestException("QUESTION_TASK_TYPE_NOT_ALLOWED",
                    "Only a written or spoken response question has a task type");
        }
        if (questionType.isProductive() && (taskType == null || !taskType.fits(questionType))) {
            throw new BadRequestException("QUESTION_TASK_TYPE_INVALID",
                    "A written response question is TASK_1 or TASK_2 and a spoken response question is PART_1, PART_2 or PART_3");
        }
    }
}
