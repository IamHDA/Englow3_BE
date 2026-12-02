package com.englow3.generation.worker;

import java.util.Base64;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.englow3.ai.api.AiJobHandler;
import com.englow3.ai.client.GenerationClient;
import com.englow3.ai.client.LlmException;
import com.englow3.exam.api.GeneratedPaperWriter;
import com.englow3.generation.service.GenerationArtifacts;
import com.englow3.generation.service.impl.GenerationSteps;
import com.englow3.generation.service.impl.GenerationSteps.Work;
import com.englow3.shared.error.DomainException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Runs one step of a generation request per job.
 * <p>
 * {@link #run} does the step's outside work - the adapter call and storage uploads - and returns what happened. Draft
 * creation and review submission use GenerationArtifacts to commit their database changes and step checkpoint
 * atomically. Other steps are recorded by {@link #complete} inside the queue's transaction. A step whose job is late or
 * repeated finds the request elsewhere and does nothing.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ContentGenerationHandler implements AiJobHandler {

    private final GenerationSteps steps;
    private final GenerationClient client;
    private final GeneratedPaperWriter papers;
    private final ObjectMapper mapper;
    private final GenerationArtifacts artifacts;

    @Override
    public String handles() {
        return "CONTENT_GENERATION";
    }

    @Override
    public Outcome run(UUID jobId, UUID requestId, String inputPayload) {
        try {
            var payload = mapper.readTree(inputPayload);
            String step = payload.path("step").asString("");
            Work work = steps.work(requestId, step);
            if (work == null || work.attempt() != payload.path("attempt").asInt(0)) {
                return Outcome.succeeded("{\"stale\":true}");
            }
            return Outcome.succeeded(work.writes() ? write(work) : switch (step) {
                case "assemble" -> assemble(work);
                case "chart" -> chart(work);
                case "finish" -> finish(work);
                default -> record(work);
            });
        } catch (LlmException e) {
            return e.isRetryable()
                    ? Outcome.transientFailure(e.getCode(), "The AI service is unavailable")
                            .retryAfter(e.getRetryAfter())
                    : Outcome.permanentFailure(e.getCode(), "The AI service refused the step");
        } catch (DomainException e) {
            return Outcome.permanentFailure(e.getCode(), e.getMessage());
        } catch (JacksonException | IllegalArgumentException e) {
            return Outcome.permanentFailure("GENERATION_RESULT_UNREADABLE", "A step's result could not be read");
        }
    }

    @Override
    public void complete(UUID requestId, String inputPayload, String outputPayload) {
        try {
            var payload = mapper.readTree(inputPayload);
            steps.apply(requestId, payload.path("step").asString(""), payload.path("attempt").asInt(0), outputPayload);
        } catch (JacksonException unreadable) {
            throw new IllegalArgumentException("Invalid generation job payload", unreadable);
        }
    }

    @Override
    public void onGaveUp(UUID requestId, String inputPayload, String errorCode) {
        try {
            var payload = mapper.readTree(inputPayload);
            steps.failAt(requestId, payload.path("step").asString(""), payload.path("attempt").asInt(0), errorCode);
        } catch (JacksonException unreadable) {
            throw new IllegalArgumentException("Invalid generation job payload", unreadable);
        }
    }

    /** One model call; the adapter returns the component with any rule problems, which complete() acts on. */
    private String write(Work work) throws JacksonException {
        ObjectNode body = mapper.createObjectNode().put("step", work.step());
        if (!"plan".equals(work.step())) {
            body.set("plan", work.components().path("plan"));
        }
        if (work.brief() != null) {
            body.put("brief", work.brief());
        }
        body.set("used_topics", mapper.valueToTree(work.usedTopics()));
        if (work.retryContext() != null) {
            body.set("previous", work.retryContext());
        }
        return client.step(body.toString());
    }

    /** Builds the set and creates its draft: one four-section paper, authored by whoever asked. */
    private String assemble(Work work) throws JacksonException {
        ObjectNode body = mapper.createObjectNode();
        body.set("components", work.components());
        JsonNode built = mapper.readTree(client.assemble(body.toString()));
        if (!built.path("problems").isEmpty()) {
            throw new IllegalArgumentException("The set misses question types: " + built.path("problems"));
        }
        artifacts.assemble(work.requestId(), built.toString());
        return "{}";
    }

    /**
     * The Writing Task 1 chart, uploaded and attached to the paper's Task 1 question set. A request that was assembled
     * before the four-section paper (its draft has no Writing section) fails here with a clear code and is not retried.
     */
    private String chart(Work work) {
        byte[] png = Base64.getDecoder().decode(work.assembly().path("chart_png_base64").asString(""));
        papers.attachTask1Chart(work.requestedByUserId(), work.examId(), papers.uploadImage(work.examId(), png));
        return "{}";
    }

    /** One Listening part recorded, uploaded and attached to the draft paper. */
    private String record(Work work) throws JacksonException {
        String part = work.step().substring("audio-".length());
        ObjectNode body = mapper.createObjectNode();
        body.set("segments", work.assembly().path("listening").path(part));
        byte[] mp3 = Base64.getDecoder()
                .decode(mapper.readTree(client.audio(body.toString())).path("mp3_base64").asString(""));
        papers.attachListeningAudio(work.requestedByUserId(), work.examId(), Integer.parseInt(part),
                papers.uploadAudio(work.examId(), mp3));
        return "{}";
    }

    /** The paper goes for review. */
    private String finish(Work work) {
        artifacts.finish(work.requestId());
        return "{}";
    }
}
