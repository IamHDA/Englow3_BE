package com.englow3.generation.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Base64;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import com.englow3.ai.api.AiJobHandler.Outcome;
import com.englow3.ai.client.GenerationClient;
import com.englow3.exam.api.GeneratedPaperWriter;
import com.englow3.generation.service.GenerationArtifacts;
import com.englow3.generation.service.impl.GenerationSteps;
import com.englow3.generation.service.impl.GenerationSteps.Work;
import com.englow3.shared.error.BadRequestException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The handler's outside work per step: what it calls and in which order. The database side is GenerationArtifacts,
 * covered by GenerationFlowIntegrationTest.
 */
class ContentGenerationHandlerTest {

    private final ObjectMapper mapper = JsonMapper.builderWithJackson2Defaults().build();
    private final GenerationSteps steps = mock(GenerationSteps.class);
    private final GenerationClient client = mock(GenerationClient.class);
    private final GeneratedPaperWriter papers = mock(GeneratedPaperWriter.class);
    private final GenerationArtifacts artifacts = mock(GenerationArtifacts.class);
    private final ContentGenerationHandler handler = new ContentGenerationHandler(steps, client, papers, mapper,
            artifacts);

    private final UUID jobId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();
    private final UUID author = UUID.randomUUID();
    private final UUID examId = UUID.randomUUID();
    private final byte[] png = { (byte) 0x89, 'P', 'N', 'G' };

    private Work work(String step, String assemblyJson) throws Exception {
        JsonNode assembly = assemblyJson == null ? null : mapper.readTree(assemblyJson);
        Work work = new Work(requestId, step, 0, author, null, mapper.createObjectNode(), null, assembly, examId,
                List.of());
        when(steps.work(requestId, step)).thenReturn(work);
        return work;
    }

    private String payload(String step) {
        return "{\"step\":\"" + step + "\",\"attempt\":0}";
    }

    @Test
    void theChartIsUploadedThenAttachedToTheTaskOneQuestionSetOfThePaper() throws Exception {
        work("chart", "{\"chart_png_base64\":\"" + Base64.getEncoder().encodeToString(png) + "\"}");
        when(papers.uploadImage(eq(examId), any())).thenReturn(examId + "/images/chart.png");

        Outcome outcome = handler.run(jobId, requestId, payload("chart"));

        assertThat(outcome.success()).isTrue();
        InOrder order = inOrder(papers);
        order.verify(papers).uploadImage(examId, png);
        order.verify(papers).attachTask1Chart(author, examId, examId + "/images/chart.png");
    }

    @Test
    void aPaperWithoutTaskOneStopsTheChartStepForGood() throws Exception {
        work("chart", "{\"chart_png_base64\":\"" + Base64.getEncoder().encodeToString(png) + "\"}");
        when(papers.uploadImage(eq(examId), any())).thenReturn("k");
        org.mockito.Mockito.doThrow(new BadRequestException("GENERATED_PAPER_NO_TASK_1", "no Task 1")).when(papers)
                .attachTask1Chart(author, examId, "k");

        Outcome outcome = handler.run(jobId, requestId, payload("chart"));

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.retryable()).isFalse();
        assertThat(outcome.errorCode()).isEqualTo("GENERATED_PAPER_NO_TASK_1");
    }

    @Test
    void aListeningPartIsRecordedUploadedAndAttachedToItsPart() throws Exception {
        work("audio-2", "{\"listening\":{\"2\":[{\"speaker\":\"Anna\",\"text\":\"Hi\",\"voice\":\"v\"}]}}");
        when(client.audio(anyString()))
                .thenReturn("{\"mp3_base64\":\"" + Base64.getEncoder().encodeToString(new byte[] { 1, 2 }) + "\"}");
        when(papers.uploadAudio(eq(examId), any())).thenReturn("audio-key");

        Outcome outcome = handler.run(jobId, requestId, payload("audio-2"));

        assertThat(outcome.success()).isTrue();
        verify(papers).attachListeningAudio(author, examId, 2, "audio-key");
    }

    @Test
    void assemblingCreatesOneDraftFromTheBuiltPaperAndNothingElse() throws Exception {
        work("assemble", null);
        String built = "{\"paper\":{},\"chart_png_base64\":\"\",\"listening\":{},\"problems\":[]}";
        when(client.assemble(anyString())).thenReturn(built);

        Outcome outcome = handler.run(jobId, requestId, payload("assemble"));

        assertThat(outcome.success()).isTrue();
        verify(artifacts).assemble(eq(requestId), anyString());
        verifyNoInteractions(papers);
    }

    @Test
    void aSetThatMissesQuestionTypesIsNotDrafted() throws Exception {
        work("assemble", null);
        when(client.assemble(anyString())).thenReturn("{\"paper\":{},\"problems\":[\"no matching\"]}");

        Outcome outcome = handler.run(jobId, requestId, payload("assemble"));

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.errorCode()).isEqualTo("GENERATION_RESULT_UNREADABLE");
        verify(artifacts, never()).assemble(any(), anyString());
    }

    @Test
    void finishingOnlySubmitsThePaper() throws Exception {
        work("finish", "{}");

        Outcome outcome = handler.run(jobId, requestId, payload("finish"));

        assertThat(outcome.success()).isTrue();
        verify(artifacts).finish(requestId);
        verifyNoInteractions(papers);
    }

    @Test
    void aLateJobForAStepTheRequestHasLeftDoesNothing() {
        when(steps.work(requestId, "chart")).thenReturn(null);

        Outcome outcome = handler.run(jobId, requestId, payload("chart"));

        assertThat(outcome.success()).isTrue();
        assertThat(outcome.outputPayload()).contains("stale");
        verifyNoInteractions(papers, artifacts);
    }
}
