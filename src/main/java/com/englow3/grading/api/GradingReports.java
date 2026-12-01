package com.englow3.grading.api;

import java.util.List;
import com.englow3.grading.entity.GradingSkill;
import com.englow3.grading.helper.GradingRubric;
import tools.jackson.databind.json.JsonMapper;

/** Compatibility contract for report consumers during the assessment migration. */
public final class GradingReports {
    private GradingReports() {
    }

    private static final JsonMapper JSON = JsonMapper.builderWithJackson2Defaults().build();

    public static String validate(String skill, String report) {
        return GradingRubric.validate(JSON, GradingSkill.valueOf(skill), report).report();
    }

    public static List<String> keys(String skill) {
        return GradingRubric.keys(GradingSkill.valueOf(skill));
    }

    public static String systemPrompt(String skill) {
        return GradingRubric.systemPrompt(GradingSkill.valueOf(skill));
    }
}
