package com.englow3.config;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@WebMvcTest(controllers = SecurityProbeController.class, properties = {
        "SUPABASE_ISSUER_URI=https://issuer.example.test/auth/v1",
        "SUPABASE_JWKS_URI=https://issuer.example.test/auth/v1/.well-known/jwks.json" })
@Import(SecurityConfig.class)
class SecurityConfigTest {
    @MockitoBean
    private com.englow3.user.api.UserDirectory userDirectory;

    @Test
    void aRevokedAdminTokenCannotReachPrivilegedEndpoints() throws Exception {
        org.mockito.Mockito.when(userDirectory.currentRole()).thenReturn("LEARNER");
        mockMvc.perform(
                get("/actuator/metrics").with(
                        org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority(
                                        "ROLE_ADMIN"))))
                .andExpect(status().isForbidden())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code")
                        .value("ROLE_CHANGED"));
    }

    @Test
    void learnerRequestsDoNotPayForBackOfficeRoleLookups() throws Exception {
        mockMvc.perform(get("/api/private-test")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()))
                .andExpect(status().isOk());
        org.mockito.Mockito.verifyNoInteractions(userDirectory);
    }

    @Test
    void diagnosticsRequireAuthentication() throws Exception {
        for (String path : new String[] { "/actuator/startup", "/actuator/metrics",
                "/actuator/metrics/hikaricp.connections.acquire" })
            mockMvc.perform(get(path)).andExpect(status().isUnauthorized());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = { "LEARNER", "STAFF" })
    void onlyAdminsCanReadStartupAndPoolDiagnostics(String role) throws Exception {
        for (String path : new String[] { "/actuator/startup", "/actuator/metrics",
                "/actuator/metrics/hikaricp.connections.acquire" })
            mockMvc.perform(get(path)
                    .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                            .user("test").roles(role)))
                    .andExpect(status().isForbidden());
    }

    @Test
    @org.springframework.security.test.context.support.WithMockUser(roles = "ADMIN")
    void adminCanReadStartupAndPoolDiagnostics() throws Exception {
        for (String path : new String[] { "/actuator/startup", "/actuator/metrics",
                "/actuator/metrics/hikaricp.connections.acquire" })
            mockMvc.perform(get(path)).andExpect(status().isOk());
    }

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Nested
    class Success {

        @Test
        void exposesHealthProbePathsWithoutAuthentication() throws Exception {
            mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
            mockMvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
            mockMvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
        }
    }

    @Nested
    class Failure {

        @Test
        void keepsApplicationEndpointsAuthenticated() throws Exception {
            mockMvc.perform(get("/api/private-test")).andExpect(status().isUnauthorized());
        }

        @Test
        void keepsAccountEndpointsAuthenticated() throws Exception {
            mockMvc.perform(get("/api/user/me/export")).andExpect(status().isUnauthorized());
            mockMvc.perform(
                    org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/user/me/erase"))
                    .andExpect(status().isUnauthorized());
        }

        /** The chat socket is gone: its old path is an ordinary route now, closed to a visitor. */
        @Test
        void keepsTheFormerChatSocketPathAuthenticated() throws Exception {
            mockMvc.perform(get("/ws/chat")).andExpect(status().isUnauthorized());
        }

        /** Every admin route is staff work at least; a learner is turned away at the filter. */
        @Test
        void keepsAdminRoutesOutOfReachOfLearners() throws Exception {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/admin/users")
                    .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                            .user("test").roles("LEARNER")))
                    .andExpect(status().isForbidden());
        }
    }
}

@RestController
class SecurityProbeController {
    @GetMapping({ "/actuator/startup", "/actuator/metrics", "/actuator/metrics/hikaricp.connections.acquire" })
    String diagnostics() {
        return "diagnostics";
    }

    @GetMapping({ "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness" })
    String health() {
        return "up";
    }

    @GetMapping("/api/private-test")
    String privateEndpoint() {
        return "private";
    }
}
