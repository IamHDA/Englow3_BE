package com.englow3.assessment.worker;

import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import com.englow3.ai.api.AiJobHandler;
import com.englow3.grading.api.ProductiveGradingEngine;
import com.englow3.assessment.service.AssessmentResultWriter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.ai.enabled", havingValue = "true")
public class ProductiveAssessmentHandler implements AiJobHandler {
    private final ProductiveGradingEngine engine;
    private final AssessmentResultWriter writer;
    private final ObjectMapper mapper;

    public String handles() {
        return "PRODUCTIVE_ASSESSMENT";
    }

    public Outcome run(UUID jobId, UUID targetId, String inputPayload) {
        try {
            if (!targetId.toString().equals(mapper.readTree(inputPayload).path("attemptId").asString("")))
                return Outcome.permanentFailure("ASSESSMENT_PAYLOAD_INVALID", "Submission identity does not match");
            Outcome result = engine.assess(inputPayload);
            if (!result.success() && result.errorCode() != null && result.errorCode().startsWith("GRADING_"))
                return new Outcome(false, null, result.errorCode().replace("GRADING_", "ASSESSMENT_"),
                        result.errorMessage(), result.retryable(), result.retryAfter());
            return result;
        } catch (tools.jackson.core.JacksonException invalid) {
            return Outcome.permanentFailure("ASSESSMENT_PAYLOAD_INVALID", "Invalid assessment input");
        }
    }

    @Override
    public void complete(UUID targetId, String inputPayload, String outputPayload) {
        try {
            JsonNode input = mapper.readTree(inputPayload);
            JsonNode result = mapper.readTree(outputPayload);
            writer.complete(targetId, input.path("revision").asInt(0), result.path("report").toString(),
                    result.path("transcript").isString() ? result.path("transcript").asString("") : null);
        } catch (tools.jackson.core.JacksonException invalid) {
            throw new IllegalArgumentException("Invalid assessment completion", invalid);
        }
    }

    public void onGaveUp(UUID id, String code) {
        writer.fail(id, code);
    }
}
