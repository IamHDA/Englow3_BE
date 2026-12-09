package com.englow3.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.englow3.friendship.controller.FriendshipController;
import com.englow3.friendship.service.FriendshipService;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The wall's published contract, read from the real Springdoc export without a database or local migrations. */
@SpringBootTest(classes = FriendshipWallOpenApiTest.ContractApplication.class, properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "spring.flyway.enabled=false", "management.endpoint.health.group.readiness.include=readinessState",
        "springdoc.api-docs.enabled=true", "springdoc.swagger-ui.enabled=false",
        "SUPABASE_ISSUER_URI=https://issuer.example.test", "SUPABASE_JWKS_URI=https://issuer.example.test/jwks" })
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("friendship-contract")
class FriendshipWallOpenApiTest {
    @Configuration(proxyBeanMethods = false)
    @Profile("friendship-contract")
    @EnableAutoConfiguration
    @Import({ FriendshipController.class, OpenApiConfig.class })
    static class ContractApplication {
    }

    @MockitoBean
    FriendshipService service;
    @MockitoBean
    JwtDecoder jwtDecoder;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;

    /** The schema published under {@code name}, whether Springdoc keys it by simple or by qualified class name. */
    private static JsonNode schema(JsonNode spec, String name) {
        JsonNode schemas = spec.path("components").path("schemas");
        for (String key : schemas.propertyNames()) {
            if (key.equals(name) || key.endsWith("." + name)) {
                return schemas.path(key);
            }
        }
        throw new AssertionError("No schema named " + name + " in " + schemas.propertyNames());
    }

    @Test
    void publishesTheWallWithItsResponseSchemas() throws Exception {
        String json = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        JsonNode spec = mapper.readTree(json);

        JsonNode ok = spec.path("paths").path("/api/friends/users/{userId}/wall").path("get").path("responses")
                .path("200");
        assertThat(ok.path("content").path("application/json").path("schema").path("$ref").asText())
                .endsWith("UserWallResponse");

        JsonNode wall = schema(spec, "UserWallResponse");
        assertThat(wall.path("properties").propertyNames()).containsExactlyInAnyOrder("userId", "relationship",
                "friendCount", "profile");
        assertThat(wall.path("properties").path("relationship").path("$ref").asText()).endsWith("RelationshipResponse");
        assertThat(wall.path("properties").path("profile").path("$ref").asText()).endsWith("WallProfileResponse");
        assertThat(wall.path("properties").path("friendCount").path("nullable").asBoolean()).isTrue();
        assertThat(wall.path("required")).extracting(JsonNode::asText).contains("friendCount");

        assertThat(schema(spec, "WallProfileResponse").path("properties").propertyNames())
                .containsExactlyInAnyOrder("userId", "displayName", "avatarUrl", "bannerUrl", "staff", "joinedAt");
    }
}
