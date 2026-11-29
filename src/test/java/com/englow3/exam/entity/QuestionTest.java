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
        return Question.create(UUID.randomUUID(), type, "Describe the chart.", DifficultyLevel.MEDIUM,
                SkillType.WRITING, null, 1, BigDecimal.ONE, null, null, rubricNotes, sampleAnswer, minimumWords);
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
    }
}
