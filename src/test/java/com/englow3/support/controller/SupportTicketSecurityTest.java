package com.englow3.support.controller;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import com.englow3.config.SecurityConfig;
import com.englow3.support.service.SupportTicketService;
import com.englow3.user.api.UserDirectory;

@WebMvcTest(controllers = { SupportTicketController.class, AdminSupportTicketController.class }, properties = {
        "SUPABASE_ISSUER_URI=https://issuer.example.test", "SUPABASE_JWKS_URI=https://issuer.example.test/jwks" })
@Import(SecurityConfig.class)
class SupportTicketSecurityTest {
    @Autowired
    MockMvc mvc;
    @MockitoBean
    SupportTicketService service;
    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    UserDirectory userDirectory;

    @Test
    void anonymousCannotReadTickets() throws Exception {
        mvc.perform(get("/api/support/tickets")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void learnerCannotReadOrModifyTheStaffQueue() throws Exception {
        mvc.perform(get("/api/admin/support/tickets").with(user("learner").roles("LEARNER")))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/admin/support/tickets/00000000-0000-0000-0000-000000000001")
                .with(user("learner").roles("LEARNER")).contentType("application/json")
                .content("{\"status\":\"CLOSED\",\"version\":0}")).andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void staffCanReadQueue() throws Exception {
        when(service.queue(isNull(), eq(0), eq(20))).thenReturn(Page.empty());
        mvc.perform(get("/api/admin/support/tickets").with(user("staff").roles("STAFF"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray());
    }

    @Test
    void blankTitleIsRejectedBeforeTheService() throws Exception {
        mvc.perform(post("/api/support/tickets").with(user("learner").roles("LEARNER")).contentType("application/json")
                .content("{\"title\":\" \",\"description\":\"Steps\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
