package com.englow3.generation.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.englow3.exam.api.GeneratedPaperWriter;
import com.englow3.generation.entity.GenerationRequest;
import com.englow3.generation.repository.GenerationRequestRepository;
import com.englow3.generation.service.impl.GenerationSteps.Work;
import com.englow3.shared.error.BadRequestException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Orchestration only: one paper draft, one checkpoint, nothing when the request has moved on. */
class GenerationArtifactsTest {

    private final ObjectMapper mapper = JsonMapper.builderWithJackson2Defaults().build();
    private final GenerationRequestRepository requestRepo = mock(GenerationRequestRepository.class);
    private final GenerationSteps steps = mock(GenerationSteps.class);
    private final GeneratedPaperWriter papers = mock(GeneratedPaperWriter.class);
    private final GenerationArtifactsImpl artifacts = new GenerationArtifactsImpl(requestRepo, steps, papers, mapper);

    private final UUID requestId = UUID.randomUUID();
    private final UUID author = UUID.randomUUID();
    private final UUID examId = UUID.randomUUID();
    private final GenerationRequest request = mock(GenerationRequest.class);

    private Work work(String step) {
        return new Work(requestId, step, 2, author, null, mapper.createObjectNode(), null, null, examId, List.of());
    }

    @Test
    void assemblingCreatesOneDraftFromThePaperAndCheckpointsItsIdWithTheMedia() throws Exception {
        when(requestRepo.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));
        when(request.isAt("assemble")).thenReturn(true);
        when(steps.work(requestId, "assemble")).thenReturn(work("assemble"));
        when(papers.createDraft(eq(author), anyString())).thenReturn(examId);
        String built = "{\"paper\":{\"metadata\":{\"title\":\"T\"}},\"chart_png_base64\":\"cG5n\","
                + "\"listening\":{\"1\":[]},\"problems\":[]}";

        artifacts.assemble(requestId, built);

        ArgumentCaptor<String> paper = ArgumentCaptor.forClass(String.class);
        verify(papers).createDraft(eq(author), paper.capture());
        assertThat(mapper.readTree(paper.getValue()).path("metadata").path("title").asString()).isEqualTo("T");
        ArgumentCaptor<String> result = ArgumentCaptor.forClass(String.class);
        verify(steps).apply(eq(requestId), eq("assemble"), eq(2), result.capture());
        JsonNode checkpoint = mapper.readTree(result.getValue());
        assertThat(checkpoint.path("examId").asString()).isEqualTo(examId.toString());
        assertThat(checkpoint.path("chart_png_base64").asString()).isEqualTo("cG5n");
        assertThat(checkpoint.has("listening")).isTrue();
        assertThat(checkpoint.has("taskIds")).isFalse();
    }

    @Test
    void aDraftThePaperWriterRefusesIsNotCheckpointed() {
        when(requestRepo.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));
        when(request.isAt("assemble")).thenReturn(true);
        when(steps.work(requestId, "assemble")).thenReturn(work("assemble"));
        when(papers.createDraft(eq(author), anyString()))
                .thenThrow(new BadRequestException("GENERATED_PAPER_INVALID", "bad"));

        assertThatThrownBy(() -> artifacts.assemble(requestId, "{\"paper\":{}}"))
                .isInstanceOf(BadRequestException.class);

        verify(steps, never()).apply(any(), anyString(), org.mockito.ArgumentMatchers.anyInt(), anyString());
    }

    @Test
    void finishingSubmitsThePaperForReviewAndNothingElse() {
        when(requestRepo.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));
        when(request.isAt("finish")).thenReturn(true);
        when(steps.work(requestId, "finish")).thenReturn(work("finish"));

        artifacts.finish(requestId);

        verify(papers).submitForReview(examId);
        ArgumentCaptor<String> result = ArgumentCaptor.forClass(String.class);
        verify(steps).apply(eq(requestId), eq("finish"), eq(2), result.capture());
        assertThat(result.getValue()).contains(examId.toString()).doesNotContain("fullTestId")
                .doesNotContain("taskIds");
    }

    @Test
    void aRepeatedOrLateJobDoesNothing() {
        when(requestRepo.findByIdForUpdate(requestId)).thenReturn(Optional.of(request));
        when(request.isAt("finish")).thenReturn(false);
        when(request.isAt("assemble")).thenReturn(false);

        artifacts.finish(requestId);
        artifacts.assemble(requestId, "{}");

        verifyNoInteractions(papers, steps);
    }
}
