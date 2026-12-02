package com.englow3.generation.service.impl;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.exam.api.GeneratedPaperWriter;
import com.englow3.generation.repository.GenerationRequestRepository;
import com.englow3.generation.service.GenerationArtifacts;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import lombok.RequiredArgsConstructor;

/** Database work only: provider calls and storage uploads stay in the handler, outside this transaction. */
@Service
@RequiredArgsConstructor
public class GenerationArtifactsImpl implements GenerationArtifacts {
    private final GenerationRequestRepository requestRepo;
    private final GenerationSteps steps;
    private final GeneratedPaperWriter papers;
    private final ObjectMapper mapper;

    @Override
    @Transactional
    public void assemble(UUID requestId, String builtJson) {
        var request = requestRepo.findByIdForUpdate(requestId).orElse(null);
        if (request == null || !request.isAt("assemble")) {
            return;
        }
        var work = steps.work(requestId, "assemble");
        JsonNode built = read(builtJson);
        UUID examId = papers.createDraft(work.requestedByUserId(), built.path("paper").toString());
        ObjectNode result = mapper.createObjectNode().put("examId", examId.toString());
        result.set("chart_png_base64", built.path("chart_png_base64"));
        result.set("listening", built.path("listening"));
        steps.apply(requestId, "assemble", work.attempt(), result.toString());
    }

    @Override
    @Transactional
    public void finish(UUID requestId) {
        var request = requestRepo.findByIdForUpdate(requestId).orElse(null);
        if (request == null || !request.isAt("finish")) {
            return;
        }
        var work = steps.work(requestId, "finish");
        papers.submitForReview(work.examId());
        steps.apply(requestId, "finish", work.attempt(),
                mapper.createObjectNode().put("examId", work.examId().toString()).toString());
    }

    private JsonNode read(String json) {
        try {
            return mapper.readTree(json);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Invalid generated assembly", e);
        }
    }
}
