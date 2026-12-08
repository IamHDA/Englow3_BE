package com.englow3.tutor.worker;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.englow3.ai.client.LlmClient;
import com.englow3.ai.client.LlmException;
import com.englow3.ai.api.AiJobHandler;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.DomainException;
import com.englow3.tutor.service.TutorReplyWriter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

@Component
@ConditionalOnProperty(name = "app.ai.enabled", havingValue = "true")
@RequiredArgsConstructor
public class TutorReplyHandler implements AiJobHandler {

    private static final Logger log = LoggerFactory.getLogger(TutorReplyHandler.class);

    private static final double TEMPERATURE = 0.3;

    private static final int MAX_OUTPUT_TOKENS = 2_048;

    // A streamed reply is saved after this many new characters or this long, whichever comes first.
    private static final int PARTIAL_SAVE_CHARS = 256;

    private static final Duration PARTIAL_SAVE_INTERVAL = Duration.ofMillis(500);

    private static final Pattern CITATION = Pattern.compile("\\[S(\\d+)\\]");

    private final LlmClient llmClient;
    private final TutorReplyWriter writer;
    private final ObjectMapper objectMapper;
    @Value("${app.tutor.streaming-enabled}")
    private boolean streamingEnabled;

    @Override
    public String jobType() {
        return "TUTOR_REPLY";
    }

    @Override
    public Outcome run(UUID jobId, UUID targetId, String inputPayload) {
        // ------------- [1]. Read the job; drop it if the reply was cancelled or replaced meanwhile -------------
        JsonNode request = readRequest(jobId, inputPayload);
        if (request == null) {
            return Outcome.permanentFailure("TUTOR_JOB_PAYLOAD_UNREADABLE",
                    "The job payload is not the shape this handler writes");
        }
        UUID messageId = UUID.fromString(request.path("messageId").asString(""));
        if (request.has("revision") && !writer.isPending(messageId, request.path("revision").asInt(0))) {
            return Outcome.permanentFailure("TUTOR_REPLY_SUPERSEDED", "This reply was cancelled or replaced");
        }

        try {
            // ------------- [2]. Ask the model, then accept the answer only if its citations are real -------------
            String response = generate(messageId, request);
            requireKnownCitations(parse(response).content(), request.path("sources").size());
            return Outcome.succeeded(response);
        } catch (LlmException providerFailure) {
            return finish(providerFailure.getCode(), providerFailure.getMessage(), providerFailure.isRetryable())
                    .retryAfter(providerFailure.getRetryAfter());
        } catch (DomainException unusable) {
            return finish(unusable.getCode(), unusable.getMessage(), false);
        }
    }

    private String generate(UUID messageId, JsonNode request) {
        // ------------- [1]. Read the prompts from the job -------------
        String system = request.path("systemPrompt").asString("");
        String user = request.path("userPrompt").asString("");
        // ------------- [2]. No turns: answer with one plain call -------------
        // Every job queued today carries "messages"; only jobs queued by an older build lack it.
        if (!request.path("messages").isArray()) {
            return llmClient.generate(system, user, TEMPERATURE, MAX_OUTPUT_TOKENS);
        }
        // ------------- [3]. Rebuild the conversation turns -------------
        List<LlmClient.Turn> turns = new ArrayList<>();
        for (JsonNode turn : request.path("messages")) {
            turns.add(new LlmClient.Turn(turn.path("role").asString(""), turn.path("content").asString("")));
        }
        // ------------- [4]. Send in one call, or stream when streaming is on -------------
        if (!streamingEnabled) {
            return llmClient.generateTurns(system, user, turns, TEMPERATURE, MAX_OUTPUT_TOKENS);
        }
        return generateStreaming(messageId, request.path("revision").asInt(0), system, user, turns);
    }

    private String generateStreaming(UUID messageId, int revision, String system, String user,
            List<LlmClient.Turn> turns) {
        // ------------- [1]. Claim a stream epoch; none means the reply is no longer pending -------------
        UUID epoch = writer.startStream(messageId, revision);
        if (epoch == null) {
            throw new LlmException("TUTOR_REPLY_SUPERSEDED", "Reply no longer pending", false);
        }

        // ------------- [2]. Save the growing text now and then, stopping if the learner cancelled -------------
        long[] lastSave = { System.nanoTime(), 0 }; // { time of the last save, text length at that save }
        return llmClient.generateStreaming(system, user, turns, TEMPERATURE, MAX_OUTPUT_TOKENS, text -> {
            boolean due = text.length() - lastSave[1] >= PARTIAL_SAVE_CHARS
                    || System.nanoTime() - lastSave[0] >= PARTIAL_SAVE_INTERVAL.toNanos();
            if (!due) {
                return;
            }
            if (!writer.partial(messageId, revision, epoch, text)) {
                throw new LlmException("TUTOR_REPLY_SUPERSEDED", "Reply was stopped", false);
            }
            lastSave[0] = System.nanoTime();
            lastSave[1] = text.length();
        });
    }

    /** The prompt numbers its sources [S1]..[Sn]; an answer citing any other number made one up. */
    private static void requireKnownCitations(String content, int sourceCount) {
        Matcher citations = CITATION.matcher(content);
        while (citations.find()) {
            int index;
            try {
                index = Integer.parseInt(citations.group(1));
            } catch (NumberFormatException tooLong) {
                throw new BadRequestException("TUTOR_CITATION_INVALID", "Invalid source reference");
            }
            if (index < 1 || index > sourceCount) {
                throw new BadRequestException("TUTOR_CITATION_INVALID", "The answer referenced an unavailable source");
            }
        }
    }

    @Override
    public void onSucceeded(UUID targetId, String inputPayload, String outputPayload) {
        Reply reply = parse(outputPayload);
        JsonNode request = readRequest(targetId, inputPayload);
        if (request != null && "MEMORY".equals(request.path("purpose").asString(""))) {
            writer.storeSummaryReply(targetId, request.path("revision").asInt(0), request.path("memoryEpoch").asLong(0),
                    request.path("memoryThroughOrder").asInt(0), reply.content(), reply.model(), reply.inputTokens(),
                    reply.outputTokens());
        } else if (request != null && request.has("revision")) {
            writer.storeReply(targetId, request.path("revision").asInt(0), reply.content(), reply.model(),
                    reply.inputTokens(), reply.outputTokens());
        } else {
            writer.storeReply(targetId, reply.content(), reply.model(), reply.inputTokens(), reply.outputTokens());
        }
    }

    private static Outcome finish(String code, String message, boolean retryable) {
        return retryable ? Outcome.transientFailure(code, message) : Outcome.permanentFailure(code, message);
    }

    @Override
    public void onGaveUp(UUID targetId, String errorCode) {
        writer.markFailed(targetId, errorCode);
    }

    record Reply(String content, String model, Integer inputTokens, Integer outputTokens) {
    }

    private Reply parse(String response) {
        // ------------- [1]. The reply must be JSON -------------
        JsonNode answer;
        try {
            answer = objectMapper.readTree(response);
        } catch (JacksonException malformed) {
            throw new BadRequestException("TUTOR_REPLY_UNREADABLE",
                    "ai_service answered with something that is not JSON");
        }

        // ------------- [2]. It must have something to show -------------
        String content = answer.path("content").asString(null);
        if (content == null || content.isBlank()) {
            throw new BadRequestException("TUTOR_REPLY_EMPTY", "The tutor returned nothing to show");
        }

        // ------------- [3]. Model and token counts, when the service sent them -------------
        return new Reply(content, answer.path("model").asString(llmClient.defaultModel()),
                answer.hasNonNull("input_tokens") ? answer.get("input_tokens").asInt(0) : null,
                answer.hasNonNull("output_tokens") ? answer.get("output_tokens").asInt(0) : null);
    }

    private JsonNode readRequest(UUID jobId, String inputPayload) {
        try {
            JsonNode request = objectMapper.readTree(inputPayload);
            return request.hasNonNull("messageId") ? request : null;
        } catch (JacksonException malformed) {
            log.error("AI job {} carries an unreadable payload", jobId, malformed);
            return null;
        }
    }

}
