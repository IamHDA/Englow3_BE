package com.englow3.grading.helper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.englow3.grading.entity.GradingSkill;
import com.englow3.shared.error.BadRequestException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class GradingRubricTest {
    private final ObjectMapper mapper = JsonMapper.builderWithJackson2Defaults().build();

    private static String report(String first, double score) {
        return """
                {"overall":9,"criteria":[{"key":"%s","score":%s,"feedback":"Specific evidence"},
                {"key":"COHERENCE_COHESION","score":6,"feedback":"Organization"},
                {"key":"LEXICAL_RESOURCE","score":6,"feedback":"Vocabulary"},
                {"key":"GRAMMATICAL_RANGE","score":6,"feedback":"Grammar"}],
                "summary":"Practice feedback","strengths":["Clear idea"],"improvements":["Develop evidence"]}
                """.formatted(first, score);
    }

    private void assertInvalid(GradingSkill skill, String json) {
        assertThatThrownBy(() -> GradingRubric.parseScored(mapper, skill, json))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void aValidReportKeepsItsFeedbackAndIsLabelledAnEstimate() throws Exception {
        var scored = GradingRubric.parseScored(mapper, GradingSkill.WRITING, report("TASK_RESPONSE", 7));

        var stored = mapper.readTree(scored.report());
        assertThat(stored.path("criteria")).hasSize(4);
        assertThat(stored.path("summary").asString()).isEqualTo("Practice feedback");
        assertThat(stored.path("estimated").asBoolean()).isTrue();
    }

    @Test
    void theOverallIsTheMeanOfTheFourCriteriaNotWhatTheReportClaims() throws Exception {
        var scored = GradingRubric.parseScored(mapper, GradingSkill.WRITING, report("TASK_RESPONSE", 7));

        assertThat(scored.overall()).isEqualByComparingTo(new BigDecimal("6.5"));
        assertThat(mapper.readTree(scored.report()).path("overall").decimalValue())
                .isEqualByComparingTo(new BigDecimal("6.5"));
    }

    @Test
    void theOverallRoundsToTheNearestHalfBand() {
        assertThat(GradingRubric.parseScored(mapper, GradingSkill.WRITING, report("TASK_RESPONSE", 6.5)).overall())
                .isEqualByComparingTo(new BigDecimal("6"));
        assertThat(GradingRubric.parseScored(mapper, GradingSkill.WRITING, report("TASK_RESPONSE", 8)).overall())
                .isEqualByComparingTo(new BigDecimal("6.5"));
    }

    @Test
    void rejectsEmptyAndNullReports() {
        for (String content : List.of("", "null", "[]")) {
            assertInvalid(GradingSkill.WRITING, content);
        }
    }

    @Test
    void rejectsAReportWithoutFourCriteria() {
        assertInvalid(GradingSkill.WRITING, """
                {"criteria":[{"key":"TASK_RESPONSE","score":7,"feedback":"a"},
                {"key":"COHERENCE_COHESION","score":6,"feedback":"b"},
                {"key":"LEXICAL_RESOURCE","score":6,"feedback":"c"}],
                "summary":"Practice feedback","strengths":[],"improvements":[]}
                """);
    }

    @Test
    void rejectsACriterionOfAnotherRubric() {
        assertInvalid(GradingSkill.WRITING, report("PRONUNCIATION", 7));
        assertInvalid(GradingSkill.SPEAKING, report("TASK_RESPONSE", 7));
    }

    @Test
    void rejectsADuplicatedCriterion() {
        assertInvalid(GradingSkill.WRITING, report("LEXICAL_RESOURCE", 7));
    }

    @Test
    void rejectsAScoreBetweenHalfBands() {
        assertInvalid(GradingSkill.WRITING, report("TASK_RESPONSE", 6.2));
    }

    @Test
    void rejectsAScoreOutsideZeroToNine() {
        assertInvalid(GradingSkill.WRITING, report("TASK_RESPONSE", 10));
        assertInvalid(GradingSkill.WRITING, report("TASK_RESPONSE", -0.5));
    }

    @Test
    void rejectsACriterionWithoutFeedback() {
        assertInvalid(GradingSkill.WRITING, report("TASK_RESPONSE", 7).replace("Specific evidence", ""));
    }

    @Test
    void rejectsAReportWithoutASummary() {
        assertInvalid(GradingSkill.WRITING, report("TASK_RESPONSE", 7).replace("Practice feedback", " "));
    }

    @Test
    void theWritingPromptAsksForTheCriteriaTheReportMustHaveInOrder() {
        assertThat(GradingRubric.systemPrompt(GradingSkill.WRITING))
                .contains("TASK_RESPONSE,COHERENCE_COHESION,LEXICAL_RESOURCE,GRAMMATICAL_RANGE")
                .doesNotContain("PRONUNCIATION");
    }

    @Test
    void theSpeakingPromptAsksForTheSpeakingCriteriaAndPointsAtTheAcousticEvidence() {
        assertThat(GradingRubric.systemPrompt(GradingSkill.SPEAKING))
                .contains("FLUENCY_COHERENCE,LEXICAL_RESOURCE,GRAMMATICAL_RANGE,PRONUNCIATION")
                .contains("acoustic speech evidence").doesNotContain("TASK_RESPONSE");
    }
}
