package com.englow3.grading.worker;

import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.englow3.ai.api.AiJobHandler;
import com.englow3.ai.client.LlmClient;
import com.englow3.ai.client.LlmException;
import com.englow3.ai.client.SpeechAssessmentClient;
import com.englow3.ai.client.SpeechAssessmentException;
import com.englow3.grading.entity.GradingSkill;
import com.englow3.grading.helper.GradingRubric;
import com.englow3.grading.service.AnswerGradingService;
import com.englow3.shared.error.DomainException;
import com.englow3.shared.storage.ObjectStorageClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.ai.enabled", havingValue = "true")
public class AnswerGradingHandler implements AiJobHandler {
    private final LlmClient llm;
    private final SpeechAssessmentClient speech;
    private final ObjectStorageClient storage;
    private final AnswerGradingService gradingService;
    private final ObjectMapper mapper;
    @Value("${app.storage.speaking-bucket:speaking}")
    private String bucket;

    @Override
    public String handles() {
        return "ANSWER_GRADING";
    }

    @Override
    public Outcome run(UUID jobId, UUID targetId, String inputPayload) {
        try {
            // ------------- [1]. Read the payload and check it is this grading's -------------
            JsonNode input = mapper.readTree(inputPayload);
            if (!targetId.toString().equals(input.path("gradingId").asString(""))) {
                return Outcome.permanentFailure("GRADING_PAYLOAD_INVALID", "Grading identity does not match");
            }
            GradingSkill skill = GradingSkill.valueOf(input.path("skill").asString(""));
            String transcript = null;
            JsonNode acoustic = null;
            // ------------- [2]. Speaking: transcribe and assess the recording -------------
            if (skill == GradingSkill.SPEAKING) {
                byte[] audio = storage.download(bucket, input.path("objectKey").asString(""));
                if (audio.length < 44 || audio[0] != 'R' || audio[1] != 'I' || audio[2] != 'F' || audio[3] != 'F'
                        || audio[8] != 'W' || audio[9] != 'A' || audio[10] != 'V' || audio[11] != 'E') {
                    return Outcome.permanentFailure("RECORDING_INVALID", "The file is not WAV audio");
                }
                acoustic = mapper.readTree(speech.assess(audio, "audio/wav", "en-US", null));
                transcript = acoustic.path("recognized_text").asString("");
                if (transcript.isBlank() || !acoustic.path("pronunciation").isNumber()
                        || !acoustic.path("fluency").isNumber()) {
                    return Outcome.permanentFailure("SPEECH_EVIDENCE_MISSING",
                            "Acoustic evidence is incomplete; request human review");
                }
            }
            // ------------- [3]. Gather the task, the response and any speech evidence -------------
            var evidence = mapper.createObjectNode();
            evidence.set("task", mapper.readTree(input.path("promptSnapshot").asString("")));
            evidence.put("response",
                    skill == GradingSkill.WRITING ? input.path("answerText").asString("") : transcript);
            if (acoustic != null) {
                var speechEvidence = mapper.createObjectNode();
                for (String field : List.of("accuracy", "fluency", "prosody", "pronunciation")) {
                    speechEvidence.set(field, acoustic.path(field));
                }
                speechEvidence.set("recording", acoustic.path("raw"));
                if (speechEvidence.path("recording").has("NBest")) {
                    speechEvidence.remove("recording");
                }
                evidence.set("speechEvidence", speechEvidence);
            }
            // ------------- [4]. Ask the model and validate its report -------------
            String raw = llm.generateStructured(GradingRubric.systemPrompt(skill), mapper.writeValueAsString(evidence),
                    3000);
            String content = mapper.readTree(raw).path("content").asString("");
            String normalized = GradingRubric.validate(mapper, skill, content).report();
            // ------------- [5]. Return the report and the transcript -------------
            var result = mapper.createObjectNode();
            result.set("report", mapper.readTree(normalized));
            result.put("transcript", transcript);
            return Outcome.succeeded(result.toString());
        } catch (LlmException e) {
            // ------------- [6]. Map provider failures to retryable or final outcomes -------------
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
        } catch (JacksonException | IllegalArgumentException e) {
            return Outcome.permanentFailure("GRADING_PAYLOAD_INVALID", "The grading response is invalid");
        }
    }

    @Override
    public void complete(UUID targetId, String inputPayload, String outputPayload) {
        try {
            JsonNode result = mapper.readTree(outputPayload);
            gradingService.recordResult(targetId, result.path("report").toString(),
                    result.path("transcript").isString() ? result.path("transcript").asString("") : null);
        } catch (JacksonException invalid) {
            throw new IllegalArgumentException("Invalid grading completion", invalid);
        }
    }

    @Override
    public void onGaveUp(UUID targetId, String errorCode) {
        gradingService.fail(targetId);
    }
}
