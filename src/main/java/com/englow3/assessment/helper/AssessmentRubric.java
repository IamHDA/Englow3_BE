package com.englow3.assessment.helper;

import java.util.List;
import com.englow3.assessment.entity.AssessmentSkill;
import com.englow3.grading.api.GradingReports;
import com.englow3.shared.error.BadRequestException;
import tools.jackson.databind.ObjectMapper;

/** Compatibility for existing assessment callers during D-EXAM-1 content migration. */
public final class AssessmentRubric {
    private AssessmentRubric() {
    }

    public static List<String> keys(AssessmentSkill skill) {
        return GradingReports.keys(skill.name());
    }

    public static String validate(ObjectMapper mapper, AssessmentSkill skill, String json) {
        try {
            return GradingReports.validate(skill.name(), json);
        } catch (BadRequestException invalid) {
            throw new BadRequestException("ASSESSMENT_REPORT_INVALID",
                    "The assessment report is incomplete or invalid");
        }
    }

    public static int wordCount(String text) {
        return text == null || text.isBlank() ? 0 : text.strip().split("\\s+").length;
    }

    public static String systemPrompt(AssessmentSkill skill) {
        return GradingReports.systemPrompt(skill.name());
    }
}
