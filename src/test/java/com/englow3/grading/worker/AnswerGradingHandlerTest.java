package com.englow3.grading.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.englow3.ai.client.LlmClient;
import com.englow3.ai.client.LlmException;
import com.englow3.ai.client.SpeechAssessmentClient;
import com.englow3.ai.client.SpeechAssessmentException;
import com.englow3.ai.entity.AiJobType;
import com.englow3.grading.service.AnswerGradingService;
import com.englow3.shared.storage.ObjectStorageClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class AnswerGradingHandlerTest {
    private static final String WRITING_REPORT = """
            {"overall":9,"criteria":[{"key":"TASK_RESPONSE","score":6,"feedback":"Task evidence"},
            {"key":"COHERENCE_COHESION","score":6,"feedback":"Organization evidence"},
            {"key":"LEXICAL_RESOURCE","score":6,"feedback":"Vocabulary evidence"},
            {"key":"GRAMMATICAL_RANGE","score":6,"feedback":"Grammar evidence"}],
            "summary":"Practice feedback","strengths":[],"improvements":["Develop examples"]}
            """;
    private static final String SPEAKING_REPORT = WRITING_REPORT.replace("TASK_RESPONSE", "FLUENCY_COHERENCE")
            .replace("COHERENCE_COHESION", "PRONUNCIATION");

    @Mock
    LlmClient llm;
    @Mock
    SpeechAssessmentClient speech;
    @Mock
    ObjectStorageClient storage;
    @Mock
    AnswerGradingService gradingService;
    ObjectMapper mapper = JsonMapper.builderWithJackson2Defaults().build();
    AnswerGradingHandler handler;
    UUID id = UUID.randomUUID();

    @BeforeEach
    void setup() {
        handler = new AnswerGradingHandler(llm, speech, storage, gradingService, mapper);
        ReflectionTestUtils.setField(handler, "bucket", "speaking");
    }

    String input(String skill) throws Exception {
        var input = mapper.createObjectNode();
        input.put("gradingId", id.toString());
        input.put("skill", skill);
        input.put("promptSnapshot", "{\"title\":\"Opinion\"}");
        input.put("answerText", "An essay response");
        input.put("objectKey", "rec/a.wav");
        return mapper.writeValueAsString(input);
    }

    static byte[] wav() {
        byte[] audio = new byte[64];
        System.arraycopy("RIFF".getBytes(), 0, audio, 0, 4);
        System.arraycopy("WAVE".getBytes(), 0, audio, 8, 4);
        return audio;
    }

    String acoustic(String recognizedText) {
        return """
                {"recognized_text":"%s","pronunciation":71,"fluency":64,"accuracy":70,"prosody":60,
                 "raw":{"segmented":false}}
                """.formatted(recognizedText);
    }

    String llmAnswering(String report) {
        return mapper.createObjectNode().put("content", report).toString();
    }

    @Test
    void handlesTheJobTypeTheQueueEnqueues() {
        assertThat(handler.jobType()).isEqualTo(AiJobType.ANSWER_GRADING.name());
    }

    @Test
    void providerOutageIsRetryableWithoutPublishingResult() throws Exception {
        when(llm.generateStructured(anyString(), anyString(), anyInt()))
                .thenThrow(new LlmException("PROVIDER_UNAVAILABLE", "private provider details", true).retryAfter("30"));

        var result = handler.run(UUID.randomUUID(), id, input("WRITING"));

        assertThat(result.success()).isFalse();
        assertThat(result.retryable()).isTrue();
        assertThat(result.retryAfter()).isEqualTo(Duration.ofSeconds(30));
        assertThat(result.errorMessage()).doesNotContain("private");
        verifyNoInteractions(gradingService);
    }

    @Test
    void aProviderRefusalIsNotWorthRetrying() throws Exception {
        when(llm.generateStructured(anyString(), anyString(), anyInt()))
                .thenThrow(new LlmException("PROVIDER_REJECTED", "private provider details", false));

        var result = handler.run(UUID.randomUUID(), id, input("WRITING"));

        assertThat(result.success()).isFalse();
        assertThat(result.retryable()).isFalse();
        assertThat(result.errorCode()).isEqualTo("PROVIDER_REJECTED");
        assertThat(result.errorMessage()).doesNotContain("private");
    }

    @Test
    void incompleteRubricNeverBecomesACompletedResult() throws Exception {
        when(llm.generateStructured(anyString(), anyString(), anyInt()))
                .thenReturn("{\"content\":\"{\\\"criteria\\\":[]}\"}");

        var result = handler.run(UUID.randomUUID(), id, input("WRITING"));

        assertThat(result.success()).isFalse();
        assertThat(result.retryable()).isFalse();
        assertThat(result.errorCode()).isEqualTo("GRADING_REPORT_INVALID");
        verifyNoInteractions(gradingService);
    }

    @Test
    void aPayloadForAnotherGradingIsRefusedBeforeAnythingIsCalled() throws Exception {
        var result = handler.run(UUID.randomUUID(), UUID.randomUUID(), input("WRITING"));

        assertThat(result.success()).isFalse();
        assertThat(result.retryable()).isFalse();
        assertThat(result.errorCode()).isEqualTo("GRADING_PAYLOAD_INVALID");
        verifyNoInteractions(llm, speech, storage, gradingService);
    }

    @Test
    void anUnreadablePayloadIsPermanent() {
        var result = handler.run(UUID.randomUUID(), id, "not json");

        assertThat(result.retryable()).isFalse();
        assertThat(result.errorCode()).isEqualTo("GRADING_PAYLOAD_INVALID");
    }

    @Test
    void anUnknownSkillIsPermanent() throws Exception {
        var result = handler.run(UUID.randomUUID(), id, input("LISTENING"));

        assertThat(result.retryable()).isFalse();
        assertThat(result.errorCode()).isEqualTo("GRADING_PAYLOAD_INVALID");
    }

    @Test
    void validReportIsNormalizedAndRecordedOnTheGradingOnlyOnCompletion() throws Exception {
        when(llm.generateStructured(anyString(), contains("An essay response"), anyInt()))
                .thenReturn(llmAnswering(WRITING_REPORT));

        var result = handler.run(UUID.randomUUID(), id, input("WRITING"));

        assertThat(result.success()).isTrue();
        verifyNoInteractions(gradingService, speech, storage);
        var report = mapper.readTree(result.outputPayload()).path("report");
        assertThat(report.path("overall").asInt()).isEqualTo(6);
        handler.onSucceeded(id, input("WRITING"), result.outputPayload());
        verify(gradingService).recordResult(eq(id), eq(report.toString()), isNull());
    }

    @Test
    void speakingIsMarkedFromTheRecordingTheRequestPointsAt() throws Exception {
        when(storage.download("speaking", "rec/a.wav")).thenReturn(wav());
        when(speech.assess(any(), eq("audio/wav"), eq("en-US"), isNull())).thenReturn(acoustic("I think that"));
        when(llm.generateStructured(anyString(), anyString(), anyInt())).thenReturn(llmAnswering(SPEAKING_REPORT));

        var result = handler.run(UUID.randomUUID(), id, input("SPEAKING"));

        assertThat(result.success()).isTrue();
        verify(llm).generateStructured(anyString(), contains("I think that"), anyInt());
        verify(llm).generateStructured(anyString(), contains("\"pronunciation\":71"), anyInt());
        assertThat(mapper.readTree(result.outputPayload()).path("transcript").asString()).isEqualTo("I think that");
        handler.onSucceeded(id, input("SPEAKING"), result.outputPayload());
        verify(gradingService).recordResult(eq(id), anyString(), eq("I think that"));
    }

    @Test
    void speakingCannotInventEvidenceFromInvalidAudio() throws Exception {
        when(storage.download(any(), eq("rec/a.wav"))).thenReturn(new byte[44]);

        var result = handler.run(UUID.randomUUID(), id, input("SPEAKING"));

        assertThat(result.errorCode()).isEqualTo("RECORDING_INVALID");
        assertThat(result.retryable()).isFalse();
        verifyNoInteractions(speech, llm, gradingService);
    }

    @Test
    void speechWithoutATranscriptIsLeftToAPerson() throws Exception {
        when(storage.download(any(), anyString())).thenReturn(wav());
        when(speech.assess(any(), anyString(), anyString(), any())).thenReturn(acoustic(" "));

        var result = handler.run(UUID.randomUUID(), id, input("SPEAKING"));

        assertThat(result.errorCode()).isEqualTo("SPEECH_EVIDENCE_MISSING");
        assertThat(result.retryable()).isFalse();
        verifyNoInteractions(llm, gradingService);
    }

    @Test
    void aSpeechOutageIsRetryableAndKeepsTheProvidersDelay() throws Exception {
        when(storage.download(any(), anyString())).thenReturn(wav());
        when(speech.assess(any(), anyString(), anyString(), any())).thenThrow(
                new SpeechAssessmentException("SPEECH_SERVICE_UNREACHABLE", "private details", true).retryAfter("20"));

        var result = handler.run(UUID.randomUUID(), id, input("SPEAKING"));

        assertThat(result.retryable()).isTrue();
        assertThat(result.retryAfter()).isEqualTo(Duration.ofSeconds(20));
        assertThat(result.errorMessage()).doesNotContain("private");
        verifyNoInteractions(llm, gradingService);
    }

    @Test
    void aRecordingTheSpeechProviderRefusesIsNotWorthRetrying() throws Exception {
        when(storage.download(any(), anyString())).thenReturn(wav());
        when(speech.assess(any(), anyString(), anyString(), any()))
                .thenThrow(new SpeechAssessmentException("AI_SERVICE_HTTP_422", "private details", false));

        var result = handler.run(UUID.randomUUID(), id, input("SPEAKING"));

        assertThat(result.retryable()).isFalse();
        assertThat(result.errorCode()).isEqualTo("AI_SERVICE_HTTP_422");
        verifyNoInteractions(llm, gradingService);
    }

    @Test
    void aCompletionThatCannotBeReadIsNotSilentlyDropped() {
        assertThatThrownBy(() -> handler.onSucceeded(id, "{}", "not json"))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(gradingService);
    }

    @Test
    void givingUpHandsTheGradingToAPerson() {
        handler.onGaveUp(id, "PROVIDER_UNAVAILABLE");

        verify(gradingService).fail(id);
    }
}
