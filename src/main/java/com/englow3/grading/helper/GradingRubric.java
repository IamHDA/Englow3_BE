package com.englow3.grading.helper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.englow3.grading.entity.GradingSkill;
import com.englow3.shared.error.BadRequestException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** What a grading report must look like, and the practice estimate computed from it. */
public final class GradingRubric {
    private GradingRubric() {
    }

    /**
     * @param report
     *            the report as stored: the checked criteria, summary, strengths and improvements, plus the overall the
     *            server computed and the label saying it is an estimate
     * @param overall
     *            mean of the four criteria on the 0-9 scale, in half bands
     */
    public record Scored(String report, BigDecimal overall) {
    }

    private static List<String> keys(GradingSkill skill) {
        return skill == GradingSkill.WRITING
                ? List.of("TASK_RESPONSE", "COHERENCE_COHESION", "LEXICAL_RESOURCE", "GRAMMATICAL_RANGE")
                : List.of("FLUENCY_COHERENCE", "LEXICAL_RESOURCE", "GRAMMATICAL_RANGE", "PRONUNCIATION");
    }

    /** The overall is always computed here: a score a model or reviewer reports for it is ignored. */
    public static Scored validate(ObjectMapper mapper, GradingSkill skill, String json) {
        try {
            JsonNode root = mapper.readTree(json);
            if (root == null || !root.isObject()) {
                throw invalid();
            }
            JsonNode criteria = root.path("criteria");
            if (!criteria.isArray() || criteria.size() != 4) {
                throw invalid();
            }
            Set<String> seen = new HashSet<>();
            BigDecimal total = BigDecimal.ZERO;
            for (JsonNode criterion : criteria) {
                String key = criterion.path("key").asString("");
                if (!keys(skill).contains(key) || !seen.add(key) || !criterion.path("score").isNumber()) {
                    throw invalid();
                }
                BigDecimal score = criterion.get("score").decimalValue();
                if (score.signum() < 0 || score.compareTo(BigDecimal.valueOf(9)) > 0
                        || score.multiply(BigDecimal.valueOf(2)).stripTrailingZeros().scale() > 0) {
                    throw invalid();
                }
                requireText(criterion, "feedback", 3000);
                total = total.add(score);
            }
            requireText(root, "summary", 4000);
            for (String key : List.of("strengths", "improvements")) {
                JsonNode list = root.path(key);
                if (!list.isArray() || list.size() > 10) {
                    throw invalid();
                }
                for (JsonNode item : list) {
                    if (!item.isString() || item.asString("").isBlank() || item.asString("").length() > 1500) {
                        throw invalid();
                    }
                }
            }
            BigDecimal overall = total.divide(BigDecimal.valueOf(4)).multiply(BigDecimal.valueOf(2))
                    .setScale(0, RoundingMode.HALF_UP).divide(BigDecimal.valueOf(2));
            var normalized = mapper.createObjectNode();
            normalized.set("criteria", criteria);
            normalized.set("summary", root.get("summary"));
            normalized.set("strengths", root.get("strengths"));
            normalized.set("improvements", root.get("improvements"));
            normalized.put("overall", overall);
            normalized.put("rubricVersion", "productive-v1");
            normalized.put("estimated", true);
            return new Scored(mapper.writeValueAsString(normalized), overall);
        } catch (JacksonException | IllegalArgumentException e) {
            throw invalid();
        }
    }

    private static void requireText(JsonNode root, String key, int maximum) {
        JsonNode value = root.path(key);
        if (!value.isString() || value.asString("").isBlank() || value.asString("").length() > maximum) {
            throw invalid();
        }
    }

    private static BadRequestException invalid() {
        return new BadRequestException("GRADING_REPORT_INVALID", "The grading report is incomplete or invalid");
    }
}
