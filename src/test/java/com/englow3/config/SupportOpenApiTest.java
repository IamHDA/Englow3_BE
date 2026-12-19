package com.englow3.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import com.englow3.support.controller.SupportTicketController;
import com.englow3.support.controller.AdminSupportTicketController;
import com.englow3.support.service.SupportTicketService;

/** Exports the actual Springdoc contract without starting a database or applying local migrations. */
@SpringBootTest(classes = SupportOpenApiTest.ContractApplication.class, properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "spring.flyway.enabled=false", "management.endpoint.health.group.readiness.include=readinessState",
        "springdoc.api-docs.enabled=true", "springdoc.swagger-ui.enabled=false",
        "SUPABASE_ISSUER_URI=https://issuer.example.test", "SUPABASE_JWKS_URI=https://issuer.example.test/jwks" })
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("support-contract")
class SupportOpenApiTest {
    @Configuration(proxyBeanMethods = false)
    @Profile("support-contract")
    @EnableAutoConfiguration
    @Import({ SupportTicketController.class, AdminSupportTicketController.class, OpenApiConfig.class })
    static class ContractApplication {
    }

    @MockitoBean
    SupportTicketService service;
    @MockitoBean
    JwtDecoder jwtDecoder;
    @Autowired
    MockMvc mvc;

    @Test
    void exportsSupportContract() throws Exception {
        String json = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(json).contains("/api/support/tickets", "/api/admin/support/tickets", "SupportTicketResponse");
        Files.writeString(Path.of("target/support-openapi.json"), json);
    }
}
