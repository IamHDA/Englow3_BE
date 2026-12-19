package com.englow3.flashcard.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.englow3.config.SecurityConfig;
import com.englow3.flashcard.dto.command.ImportPersonalCardsCommand;
import com.englow3.flashcard.dto.command.PersonalCardDuplicatePolicy;
import com.englow3.flashcard.dto.result.PersonalCardImportResult;
import com.englow3.flashcard.service.PersonalFlashcardService;
import com.englow3.user.api.UserDirectory;

@WebMvcTest(controllers = PersonalFlashcardController.class, properties = {
        "SUPABASE_ISSUER_URI=https://issuer.example.test/auth/v1",
        "SUPABASE_JWKS_URI=https://issuer.example.test/auth/v1/.well-known/jwks.json" })
@Import(SecurityConfig.class)
class PersonalFlashcardControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private UserDirectory userDirectory;

    @MockitoBean
    private PersonalFlashcardService personalFlashcardService;

    @Test
    void invalidNestedDuplicateIsRejectedBeforeSkipPolicyCanDiscardIt() throws Exception {
        UUID setId = UUID.randomUUID();
        String tooLongExample = "x".repeat(1001);

        mockMvc.perform(post("/api/flashcards/my-sets/{id}/cards/import", setId)
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_LEARNER")))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"cards":[{"lemma":"valid","definitionVi":"meaning"},
                         {"lemma":"valid","definitionVi":"meaning","exampleSentence":"%s"}],
                         "duplicatePolicy":"SKIP_EXACT"}
                        """.formatted(tooLongExample))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        verifyNoInteractions(personalFlashcardService);
    }

    @Test
    void nullCardElementsAreRejectedAsInvalidInput() throws Exception {
        mockMvc.perform(post("/api/flashcards/my-sets/{id}/cards/import", UUID.randomUUID())
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_LEARNER")))
                .contentType(MediaType.APPLICATION_JSON).content("{\"cards\":[null]}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        verifyNoInteractions(personalFlashcardService);
    }

    @Test
    void defaultsThePolicyToKeepAndReturnsCreatedCounts() throws Exception {
        UUID setId = UUID.randomUUID();
        when(personalFlashcardService.importCards(any(), any())).thenReturn(new PersonalCardImportResult(setId, 2, 0));

        mockMvc.perform(post("/api/flashcards/my-sets/{id}/cards/import", setId)
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_LEARNER")))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"cards":[{"lemma":"one","definitionVi":"one"},
                         {"lemma":"two","definitionVi":"two"}]}
                        """)).andExpect(status().isCreated()).andExpect(jsonPath("$.setId").value(setId.toString()))
                .andExpect(jsonPath("$.importedCount").value(2)).andExpect(jsonPath("$.skippedCount").value(0));

        ArgumentCaptor<ImportPersonalCardsCommand> command = ArgumentCaptor.forClass(ImportPersonalCardsCommand.class);
        verify(personalFlashcardService).importCards(org.mockito.ArgumentMatchers.eq(setId), command.capture());
        assertThat(command.getValue().duplicatePolicy()).isEqualTo(PersonalCardDuplicatePolicy.KEEP);
        assertThat(command.getValue().cards()).hasSize(2);
    }
}
