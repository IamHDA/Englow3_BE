package com.englow3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.englow3.support.PostgresIntegrationTest;

import tools.jackson.databind.ObjectMapper;

/** Verifies the published contract and exports it for BFF type generation without a shared database. */
@TestPropertySource(properties = { "springdoc.api-docs.enabled=true", "springdoc.paths-to-match=/api/**",
        "springdoc.packages-to-exclude=com.englow3.config" })
class ApiSurfaceIntegrationTest extends PostgresIntegrationTest {

    @Autowired
    private WebApplicationContext web;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void exposesAuthoringAndPagedTutorHistoryWithoutTheRetiredEndpoints() throws Exception {
        String spec = MockMvcBuilders.webAppContextSetup(web).apply(springSecurity()).build()
                .perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var paths = mapper.readTree(spec).path("paths");

        for (var endpoint : Map
                .ofEntries(Map.entry("/api/admin/flashcards/sets", "post"),
                        Map.entry("/api/admin/flashcards/sets/{id}/cards", "post"),
                        Map.entry("/api/admin/quizzes", "post"), Map.entry("/api/admin/quizzes/{id}/questions", "post"),
                        Map.entry("/api/admin/dictation/lessons", "post"),
                        Map.entry("/api/admin/dictation/lessons/{id}/sentences", "post"),
                        Map.entry("/api/admin/speaking/prompts", "post"), Map.entry("/api/admin/exams", "post"),
                        Map.entry("/api/admin/exams/{id}/content", "put"), Map.entry("/api/tutor/conversations", "get"))
                .entrySet()) {
            assertThat(paths.path(endpoint.getKey()).has(endpoint.getValue()))
                    .as("retired %s %s", endpoint.getValue(), endpoint.getKey()).isFalse();
        }
        assertThat(paths.has("/api/admin/exams/{id}")).isFalse();

        for (String endpoint : new String[] { "/api/flashcards/my-sets",
                "/api/flashcards/my-sets/{id}/cards/import" }) {
            var responses = paths.path(endpoint).path("post").path("responses");
            assertThat(responses.has("201")).as("201 response for %s", endpoint).isTrue();
            assertThat(responses.has("200")).as("no misleading 200 response for %s", endpoint).isFalse();
        }

        assertThat(paths.path("/api/admin/flashcards/sets/{id}/import").path("post").path("operationId").asText())
                .isEqualTo("importCards");
        assertThat(paths.path("/api/flashcards/my-sets/{id}/cards/import").path("post").path("operationId").asText())
                .isEqualTo("importPersonalCards");

        for (String base : new String[] { "/api/admin/flashcards/sets", "/api/admin/quizzes",
                "/api/admin/dictation/lessons", "/api/admin/speaking/prompts", "/api/admin/exams" }) {
            assertThat(paths.path(base).has("get")).as("catalogue %s", base).isTrue();
            assertThat(paths.path(base + "/authoring").has("post")).as("create %s", base).isTrue();
            assertThat(paths.path(base + "/{id}/authoring").has("get")).as("read %s", base).isTrue();
            assertThat(paths.path(base + "/{id}/authoring").has("put")).as("edit %s", base).isTrue();
        }
        assertThat(paths.path("/api/tutor/history").has("get")).isTrue();
        assertThat(paths.path("/api/tutor/conversations/{id}").has("get")).isTrue();

        Files.writeString(Path.of("target/openapi.json"), spec);
    }
}
