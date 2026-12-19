package com.englow3.exam.dto.response;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.exam.dto.result.LearnerExamPaperResult.QuestionResult;
import com.englow3.exam.entity.DifficultyLevel;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.SkillType;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The result screen of web and mobile labels the first Writing criterion from {@code taskType} (BFF exam paper). */
class LearnerExamPaperResponseTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void carriesTheTaskTypeOfProductiveQuestions() {
        JsonNode task1 = questionJson(QuestionType.WRITTEN_RESPONSE, ResponseTaskType.TASK_1);
        JsonNode part3 = questionJson(QuestionType.SPOKEN_RESPONSE, ResponseTaskType.PART_3);

        assertThat(task1.get("taskType").asString()).isEqualTo("TASK_1");
        assertThat(part3.get("taskType").asString()).isEqualTo("PART_3");
    }

    @Test
    void taskTypeIsPresentButNullOnOtherQuestions() {
        JsonNode choice = questionJson(QuestionType.SINGLE_CHOICE, null);

        assertThat(choice.has("taskType")).isTrue();
        assertThat(choice.get("taskType").isNull()).isTrue();
    }

    /** Only the label travels: the rubric and the sample answer stay out of the learner paper. */
    @Test
    void neverExposesTheRubricOrTheSampleAnswer() {
        JsonNode question = questionJson(QuestionType.WRITTEN_RESPONSE, ResponseTaskType.TASK_2);

        assertThat(question.has("rubricNotes")).isFalse();
        assertThat(question.has("sampleAnswer")).isFalse();
        assertThat(question.has("minimumWords")).isFalse();
    }

    private JsonNode questionJson(QuestionType type, ResponseTaskType taskType) {
        var question = new QuestionResult(UUID.randomUUID(), type, "content", DifficultyLevel.MEDIUM, SkillType.WRITING,
                null, 1, BigDecimal.ONE, List.of(), 1, 1, type == QuestionType.SINGLE_CHOICE ? 1 : 0, taskType);
        return mapper.valueToTree(LearnerExamPaperResponse.QuestionResponse.from(question));
    }
}
