package com.englow3.grading.service.impl;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import com.englow3.ai.api.AiJobHandler.Outcome;
import com.englow3.ai.client.*;
import com.englow3.grading.api.ProductiveGradingEngine;
import com.englow3.grading.entity.GradingSkill;
import com.englow3.grading.helper.GradingRubric;
import com.englow3.shared.error.DomainException;
import com.englow3.shared.storage.ObjectStorageClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.ai.enabled", havingValue = "true")
public class ProductiveGradingEngineImpl implements ProductiveGradingEngine {
    private final LlmClient llm;
    private final SpeechAssessmentClient speech;
    private final ObjectStorageClient storage;
    private final ObjectMapper mapper;
    @Value("${app.storage.speaking-bucket:speaking}")
    private String bucket = "speaking";

    public Outcome assess(String inputPayload) {
        try {
            JsonNode input = mapper.readTree(inputPayload);
            GradingSkill skill = GradingSkill.valueOf(input.path("skill").asString(""));
            String transcript = null;
            JsonNode acoustic = null;
            if (skill == GradingSkill.SPEAKING) {
                byte[] audio = storage.download(bucket, input.path("objectKey").asString(""));
                if (audio.length < 44 || audio[0] != 'R' || audio[1] != 'I' || audio[2] != 'F' || audio[3] != 'F'
                        || audio[8] != 'W' || audio[9] != 'A' || audio[10] != 'V' || audio[11] != 'E') {
                    return Outcome.permanentFailure("RECORDING_INVALID", "The file is not WAV audio");
                }
                acoustic = mapper.readTree(speech.assess(audio, input.path("contentType").asString(""), "en-US", null));
                transcript = acoustic.path("recognized_text").asString("");
                if (transcript.isBlank() || !acoustic.path("pronunciation").isNumber()
                        || !acoustic.path("fluency").isNumber()) {
                    return Outcome.permanentFailure("SPEECH_EVIDENCE_MISSING",
                            "Acoustic evidence is incomplete; request human review");
                }
            }
            var evidence = mapper.createObjectNode();
            evidence.set("task", mapper.readTree(input.path("taskSnapshot").asString("")));
            evidence.put("response",
                    skill == GradingSkill.WRITING ? input.path("answerText").asString("") : transcript);
            if (acoustic != null) {
                var speechEvidence = mapper.createObjectNode();
                for (String field : List.of("accuracy", "fluency", "prosody", "pronunciation")) {
                    speechEvidence.set(field, acoustic.path(field));
                }
                speechEvidence.set("recording", acoustic.path("raw"));
                // Do not send provider raw responses or an unbounded phoneme list to an LLM.
                if (speechEvidence.path("recording").has("NBest")) {
                    speechEvidence.remove("recording");
                }
                evidence.set("speechEvidence", speechEvidence);
            }
            String raw = llm.generateStructured(GradingRubric.systemPrompt(skill), mapper.writeValueAsString(evidence),
                    3000);
            String content = mapper.readTree(raw).path("content").asString("");
            String normalized = GradingRubric.validate(mapper, skill, content).report();
            var result = mapper.createObjectNode();
            result.set("report", mapper.readTree(normalized));
            result.put("transcript", transcript);
            return Outcome.succeeded(result.toString());
        } catch (LlmException e) {
            return e.isRetryable()
                    ? Outcome.transientFailure(e.getCode(), "The grading provider is unavailable")
                            .retryAfter(e.getRetryAfter())
                    : Outcome.permanentFailure(e.getCode(), "The grading provider rejected the request");
        } catch (SpeechAssessmentException e) {
            return e.isRetryable() ? Outcome.transientFailure(e.getCode(), "Speech assessment is unavailable")
                    .retryAfter(e.getRetryAfter())
                    : Outcome.permanentFailure(e.getCode(), "Speech could not be assessed");
        } catch (DomainException e) {
            return Outcome.permanentFailure(e.getCode(), e.getMessage());
        } catch (tools.jackson.core.JacksonException | IllegalArgumentException e) {
            return Outcome.permanentFailure("GRADING_PAYLOAD_INVALID", "The grading response is invalid");
        }
    }
}
