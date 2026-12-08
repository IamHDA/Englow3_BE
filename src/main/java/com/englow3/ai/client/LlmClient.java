package com.englow3.ai.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(name = "app.ai.enabled", havingValue = "true")
public class LlmClient {

    private static final String GENERATE_PATH = "/internal/v1/llm/generate";
    private static final String STREAM_PATH = "/internal/v1/llm/stream";
    private static final String INTERNAL_KEY_HEADER = "X-Internal-Api-Key";
    // Far beyond any real tutor answer: past it the model is looping, not explaining.
    private static final int MAX_STREAMED_CHARS = 200_000;
    private static final ObjectMapper STREAM_MAPPER = JsonMapper.builderWithJackson2Defaults().build();

    private final RestClient restClient;
    private final String defaultModel;

    public LlmClient(@Value("${app.ai.base-url}") String baseUrl,
            @Value("${app.ai.internal-api-key:}") String internalApiKey,
            @Value("${app.ai.default-model}") String defaultModel,
            @Value("${app.ai.connect-timeout:5s}") Duration connectTimeout,
            @Value("${app.ai.read-timeout:55s}") Duration readTimeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);

        this.defaultModel = defaultModel;
        this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory)
                .defaultHeader(INTERNAL_KEY_HEADER, internalApiKey).build();
    }

    public String generate(String systemPrompt, String userPrompt, double temperature, int maxOutputTokens) {
        return request(systemPrompt, userPrompt, temperature, maxOutputTokens, false);
    }

    public String generateStructured(String systemPrompt, String userPrompt, int maxOutputTokens) {
        return request(systemPrompt, userPrompt, 0.1, maxOutputTokens, true);
    }

    public String generateStreaming(String systemPrompt, String userPrompt, List<Turn> turns, double temperature,
            int maxOutputTokens, Consumer<String> partial) {
        // ------------- [1]. Build the request -------------
        Map<String, Object> body = requestBody(systemPrompt, userPrompt, temperature, maxOutputTokens, turns);
        try {
            // ------------- [2]. Send it and read the stream as it arrives -------------
            return restClient.post().uri(STREAM_PATH).contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.TEXT_EVENT_STREAM).body(body).exchange((request, response) -> {
                        if (response.getStatusCode().isError()) {
                            throw httpFailure(response);
                        }
                        try (BufferedReader reader = new BufferedReader(
                                new InputStreamReader(response.getBody(), StandardCharsets.UTF_8))) {
                            return readStream(reader, partial);
                        }
                    });
        } catch (RestClientException failure) {
            // ------------- [3]. The connection itself failed -------------
            throw new LlmException("TUTOR_SERVICE_UNREACHABLE", "AI stream connection failed", true);
        }
    }

    /**
     * Reads the "data: {json}" lines of the stream: each delta grows the text, an error ends the stream, and the
     * closing result must carry exactly the text the deltas built, or some of it was lost on the way.
     */
    private static String readStream(BufferedReader reader, Consumer<String> partial) throws IOException {
        StringBuilder text = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            // ------------- [1]. Skip blank separators and any line that is not an event -------------
            if (!line.startsWith("data:")) {
                continue;
            }
            JsonNode event = STREAM_MAPPER.readTree(line.substring("data:".length()).strip());

            // ------------- [2]. The service reported a failure mid-stream -------------
            if (event.has("error")) {
                throw streamFailure(event.path("error"));
            }

            // ------------- [3]. More text: grow the reply and hand it to the caller -------------
            if (event.has("delta")) {
                text.append(event.path("delta").asString(""));
                if (text.length() > MAX_STREAMED_CHARS) {
                    throw new LlmException("TUTOR_REPLY_UNREADABLE", "Reply too large", false);
                }
                partial.accept(text.toString());
            }

            // ------------- [4]. The final result: it must match the text the deltas built -------------
            if (event.has("result")) {
                if (!text.toString().equals(event.path("result").path("content").asString(""))) {
                    throw new LlmException("TUTOR_STREAM_INTERRUPTED", "Incomplete stream", true);
                }
                return STREAM_MAPPER.writeValueAsString(event.path("result"));
            }
        }
        throw new LlmException("TUTOR_STREAM_INTERRUPTED", "Stream ended without a result", true);
    }

    private static LlmException streamFailure(JsonNode error) {
        LlmException failure = new LlmException(AiServiceFailure.code(error, "AI_STREAM_FAILED"), "AI stream failed",
                error.path("retryable").asBoolean(false));
        if (error.path("retry_after_seconds").canConvertToInt()) {
            failure.retryAfter(error.path("retry_after_seconds").asString(""));
        }
        return failure;
    }

    private static LlmException httpFailure(ClientHttpResponse response) throws IOException {
        var failure = AiServiceFailure.decode(response.getBody(), "AI_SERVICE_HTTP_" + response.getStatusCode().value(),
                SpeechAssessmentClient.retryable(response.getStatusCode()));
        return new LlmException(failure.code(), "ai_service answered %s".formatted(response.getStatusCode()),
                failure.retryable()).retryAfter(response.getHeaders().getFirst("Retry-After"));
    }

    public record Turn(String role, String content) {
    }

    public String generateTurns(String systemPrompt, String userPrompt, List<Turn> turns, double temperature,
            int maxOutputTokens) {
        return request(systemPrompt, userPrompt, temperature, maxOutputTokens, false, turns);
    }

    private String request(String systemPrompt, String userPrompt, double temperature, int maxOutputTokens,
            boolean jsonOutput) {
        return request(systemPrompt, userPrompt, temperature, maxOutputTokens, jsonOutput, null);
    }

    private String request(String systemPrompt, String userPrompt, double temperature, int maxOutputTokens,
            boolean jsonOutput, List<Turn> turns) {
        Map<String, Object> body = requestBody(systemPrompt, userPrompt, temperature, maxOutputTokens, turns);
        body.put("json_output", jsonOutput);

        try {
            return restClient.post().uri(GENERATE_PATH).contentType(MediaType.APPLICATION_JSON).body(body).retrieve()
                    .onStatus(HttpStatusCode::isError, (request, response) -> {
                        throw httpFailure(response);
                    }).body(String.class);
        } catch (RestClientException transportFailure) {
            throw new LlmException("TUTOR_SERVICE_UNREACHABLE", transportFailure.getMessage(), true);
        }
    }

    private Map<String, Object> requestBody(String systemPrompt, String userPrompt, double temperature,
            int maxOutputTokens, List<Turn> turns) {
        Map<String, Object> body = new LinkedHashMap<>(Map.of("model", defaultModel, "system_prompt", systemPrompt,
                "user_prompt", userPrompt, "temperature", temperature, "max_output_tokens", maxOutputTokens));
        if (turns != null) {
            body.put("messages", turns);
            body.put("reasoning_effort", "low");
        }
        return body;
    }

    public String defaultModel() {
        return defaultModel;
    }
}
