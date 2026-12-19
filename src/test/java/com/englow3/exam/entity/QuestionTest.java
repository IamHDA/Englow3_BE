package com.englow3.exam.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.englow3.shared.error.BadRequestException;

class QuestionTest {

    private static Question question(QuestionType type, String rubricNotes, String sampleAnswer, Integer minimumWords) {
        ResponseTaskType taskType = switch (type) {
            case WRITTEN_RESPONSE -> ResponseTaskType.TASK_1;
            case SPOKEN_RESPONSE -> ResponseTaskType.PART_1;
            default -> null;
        };
        return question(type, taskType, rubricNotes, sampleAnswer, minimumWords);
    }

    private static Question question(QuestionType type, ResponseTaskType taskType) {
        return question(type, taskType, null, null, null);
    }

    private static Question question(QuestionType type, ResponseTaskType taskType, String rubricNotes,
            String sampleAnswer, Integer minimumWords) {
        return Question.create(UUID.randomUUID(), type, "Describe the chart.", DifficultyLevel.MEDIUM,
                SkillType.WRITING, null, 1, BigDecimal.ONE, null, null, rubricNotes, sampleAnswer, minimumWords,
                taskType);
    }

    @Nested
    class Success {

        @Test
        void aChoiceQuestionCarriesNoProductiveFields() {
            Question question = question(QuestionType.SINGLE_CHOICE, null, null, null);

            assertThat(question.getRubricNotes()).isNull();
            assertThat(question.getSampleAnswer()).isNull();
            assertThat(question.getMinimumWords()).isNull();
        }

        @Test
        void aWrittenResponseCarriesRubricSampleAndMinimumWords() {
            Question question = question(QuestionType.WRITTEN_RESPONSE, "Bands 7+: all trends", "The chart shows...",
                    150);

            assertThat(question.getRubricNotes()).isEqualTo("Bands 7+: all trends");
            assertThat(question.getSampleAnswer()).isEqualTo("The chart shows...");
            assertThat(question.getMinimumWords()).isEqualTo(150);
        }

        @Test
        void aWrittenResponseNeedsNoMinimumWords() {
            assertThat(question(QuestionType.WRITTEN_RESPONSE, null, null, null).getMinimumWords()).isNull();
        }

        @Test
        void aSpokenResponseCarriesRubricAndSampleButNoWordCount() {
            Question question = question(QuestionType.SPOKEN_RESPONSE, "Look for fluency", "Well, I live in...", null);

            assertThat(question.getRubricNotes()).isEqualTo("Look for fluency");
            assertThat(question.getSampleAnswer()).isEqualTo("Well, I live in...");
            assertThat(question.getMinimumWords()).isNull();
        }

        @Test
        void aChoiceQuestionHasNoTaskType() {
            assertThat(question(QuestionType.SINGLE_CHOICE, null).getTaskType()).isNull();
        }

        @Test
        void aWrittenResponseIsTaskOneOrTaskTwo() {
            assertThat(question(QuestionType.WRITTEN_RESPONSE, ResponseTaskType.TASK_1).getTaskType())
                    .isEqualTo(ResponseTaskType.TASK_1);
            assertThat(question(QuestionType.WRITTEN_RESPONSE, ResponseTaskType.TASK_2).getTaskType())
                    .isEqualTo(ResponseTaskType.TASK_2);
        }

        @Test
        void aSpokenResponseIsPartOneTwoOrThree() {
            assertThat(question(QuestionType.SPOKEN_RESPONSE, ResponseTaskType.PART_1).getTaskType())
                    .isEqualTo(ResponseTaskType.PART_1);
            assertThat(question(QuestionType.SPOKEN_RESPONSE, ResponseTaskType.PART_2).getTaskType())
                    .isEqualTo(ResponseTaskType.PART_2);
            assertThat(question(QuestionType.SPOKEN_RESPONSE, ResponseTaskType.PART_3).getTaskType())
                    .isEqualTo(ResponseTaskType.PART_3);
        }
    }

    @Nested
    class Failure {

        @Test
        void refusesRubricNotesOnAChoiceQuestion() {
            assertThatThrownBy(() -> question(QuestionType.SINGLE_CHOICE, "rubric", null, null))
                    .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                    .isEqualTo("QUESTION_PRODUCTIVE_FIELDS_NOT_ALLOWED");
        }

        @Test
        void refusesASampleAnswerOnATextEntryQuestion() {
            assertThatThrownBy(() -> question(QuestionType.TEXT_ENTRY, null, "sample", null))
                    .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                    .isEqualTo("QUESTION_PRODUCTIVE_FIELDS_NOT_ALLOWED");
        }

        @Test
        void refusesAMinimumWordCountOnASpokenResponse() {
            assertThatThrownBy(() -> question(QuestionType.SPOKEN_RESPONSE, null, null, 100))
                    .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                    .isEqualTo("QUESTION_MINIMUM_WORDS_NOT_ALLOWED");
        }

        @Test
        void refusesAMinimumWordCountOutsideOneToAThousand() {
            assertThatThrownBy(() -> question(QuestionType.WRITTEN_RESPONSE, null, null, 0))
                    .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                    .isEqualTo("QUESTION_MINIMUM_WORDS_INVALID");
            assertThatThrownBy(() -> question(QuestionType.WRITTEN_RESPONSE, null, null, 1001))
                    .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                    .isEqualTo("QUESTION_MINIMUM_WORDS_INVALID");
        }

        @Test
        void refusesAWrittenOrSpokenResponseWithoutATaskType() {
            assertThatThrownBy(() -> question(QuestionType.WRITTEN_RESPONSE, null))
                    .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                    .isEqualTo("QUESTION_TASK_TYPE_INVALID");
            assertThatThrownBy(() -> question(QuestionType.SPOKEN_RESPONSE, null))
                    .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                    .isEqualTo("QUESTION_TASK_TYPE_INVALID");
        }

        @Test
        void refusesAPartOnAWrittenResponse() {
            assertThatThrownBy(() -> question(QuestionType.WRITTEN_RESPONSE, ResponseTaskType.PART_2))
                    .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                    .isEqualTo("QUESTION_TASK_TYPE_INVALID");
        }

        @Test
        void refusesATaskOnASpokenResponse() {
            assertThatThrownBy(() -> question(QuestionType.SPOKEN_RESPONSE, ResponseTaskType.TASK_1))
                    .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                    .isEqualTo("QUESTION_TASK_TYPE_INVALID");
        }

        @Test
        void refusesATaskTypeOnAChoiceQuestion() {
            assertThatThrownBy(() -> question(QuestionType.SINGLE_CHOICE, ResponseTaskType.TASK_1))
                    .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                    .isEqualTo("QUESTION_TASK_TYPE_NOT_ALLOWED");
        }
    }

    /** The content check runs this on its own before any row of the old paper is deleted. */
    @Test
    void checksTheFieldsWithoutBuildingAQuestion() {
        Question.requireFieldsFit(QuestionType.WRITTEN_RESPONSE, "notes", "sample", 250, ResponseTaskType.TASK_2);

        assertThatThrownBy(() -> Question.requireFieldsFit(QuestionType.SINGLE_CHOICE, "notes", null, null, null))
                .isInstanceOf(BadRequestException.class)
                .hasFieldOrPropertyWithValue("code", "QUESTION_PRODUCTIVE_FIELDS_NOT_ALLOWED");
    }
}
