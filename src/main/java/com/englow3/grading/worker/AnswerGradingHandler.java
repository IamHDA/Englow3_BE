package com.englow3.grading.worker;

import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import com.englow3.ai.api.AiJobHandler;
import com.englow3.grading.api.ProductiveGradingEngine;
import com.englow3.grading.service.AnswerGradingService;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.ai.enabled", havingValue = "true")
public class AnswerGradingHandler implements AiJobHandler {
    private final ProductiveGradingEngine engine;
    private final AnswerGradingService writer;
    private final ObjectMapper mapper;

    public String handles() {
        return "ANSWER_GRADING";
    }

    public Outcome run(UUID jobId, UUID targetId, String payload) {
        try {
            if (!targetId.toString().equals(mapper.readTree(payload).path("gradingId").asString("")))
                return Outcome.permanentFailure("GRADING_PAYLOAD_INVALID", "Grading identity does not match");
            return engine.assess(payload);
        } catch (tools.jackson.core.JacksonException invalid) {
            return Outcome.permanentFailure("GRADING_PAYLOAD_INVALID", "Invalid grading input");
        }
    }

    public void complete(UUID id, String input, String output) {
        var result = mapper.readTree(output);
        writer.recordResult(id, result.path("report").toString(),
                result.path("transcript").isString() ? result.path("transcript").asString() : null);
    }

    public void onGaveUp(UUID id, String code) {
        writer.fail(id, code);
    }
}
