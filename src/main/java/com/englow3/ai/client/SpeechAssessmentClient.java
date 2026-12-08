package com.englow3.ai.client;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
@ConditionalOnProperty(name = "app.ai.enabled", havingValue = "true")
public class SpeechAssessmentClient {

    private static final String ASSESS_PATH = "/internal/v1/speech/assess";
    private static final String INTERNAL_KEY_HEADER = "X-Internal-Api-Key";

    private final RestClient restClient;

    public SpeechAssessmentClient(@Value("${app.ai.base-url}") String baseUrl,
            @Value("${app.ai.internal-api-key:}") String internalApiKey,
            @Value("${app.ai.connect-timeout:5s}") Duration connectTimeout,
            @Value("${app.ai.speech-read-timeout:70s}") Duration readTimeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);

        this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory)
                .defaultHeader(INTERNAL_KEY_HEADER, internalApiKey).build();
    }

    public String assess(byte[] audio, String contentType, String locale, String referenceText) {
        // ------------- [1]. Build the multipart form -------------
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("audio", new NamedByteArrayResource(audio, "recording", contentType));
        form.add("locale", locale);
        if (referenceText != null) {
            form.add("reference_text", referenceText);
        }

        try {
            // ------------- [2]. Send it, decoding any error the service answers -------------
            return restClient.post().uri(ASSESS_PATH).contentType(MediaType.MULTIPART_FORM_DATA).body(form).retrieve()
                    .onStatus(HttpStatusCode::isError, (request, response) -> {
                        var failure = AiServiceFailure.decode(response.getBody(),
                                "AI_SERVICE_HTTP_" + response.getStatusCode().value(),
                                retryable(response.getStatusCode()));
                        throw new SpeechAssessmentException(failure.code(),
                                "ai_service answered %s".formatted(response.getStatusCode()), failure.retryable())
                                        .retryAfter(response.getHeaders().getFirst("Retry-After"));
                    }).body(String.class);
        } catch (RestClientException transportFailure) {
            // ------------- [3]. The connection itself failed -------------
            throw new SpeechAssessmentException("SPEECH_SERVICE_UNREACHABLE", transportFailure.getMessage(), true);
        }
    }

    static boolean retryable(HttpStatusCode status) {
        if (status.is5xxServerError()) {
            return true;
        }
        return status.value() == 408 || status.value() == 429;
    }

    private static final class NamedByteArrayResource extends ByteArrayResource {

        private final String filename;

        private NamedByteArrayResource(byte[] content, String baseName, String contentType) {
            super(content);
            this.filename = baseName + extensionFor(contentType);
        }

        @Override
        public String getFilename() {
            return filename;
        }

        private static String extensionFor(String contentType) {
            return switch (contentType) {
                case "audio/ogg" -> ".ogg";
                case "audio/wav", "audio/x-wav" -> ".wav";
                default -> ".bin";
            };
        }
    }
}
