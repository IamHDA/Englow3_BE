package com.englow3.authoringdraft.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.authoringdraft.dto.result.AuthoringDraftResult;
import com.englow3.authoringdraft.dto.result.AuthoringDraftSummaryResult;
import com.englow3.authoringdraft.dto.result.SavedAuthoringDraftResult;
import com.englow3.authoringdraft.service.AuthoringDraftService;
import com.englow3.config.SecurityConfig;
import com.englow3.shared.error.ConflictException;
import com.englow3.user.api.UserDirectory;

import tools.jackson.databind.json.JsonMapper;

/**
 * The HTTP contract the editor is built against: status codes, the {@code new} placeholder, who may call, and the field
 * names. What a draft may hold and when it conflicts is the service's.
 */
@WebMvcTest(controllers = AdminAuthoringDraftController.class, properties = {
        "SUPABASE_ISSUER_URI=https://issuer.example.test/auth/v1",
        "SUPABASE_JWKS_URI=https://issuer.example.test/auth/v1/.well-known/jwks.json" })
@Import(SecurityConfig.class)
class AdminAuthoringDraftControllerTest {

    private static final String BASE = "/api/admin/authoring-drafts";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private UserDirectory userDirectory;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private AuthoringDraftService draftService;

    private final UUID content = UUID.randomUUID();
    private final Instant savedAt = Instant.parse("2026-12-09T10:00:00Z");

    private MockHttpServletRequestBuilder as(String role, MockHttpServletRequestBuilder request) {
        when(userDirectory.currentRole()).thenReturn(role);
        return request.with(jwt().authorities(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    private MockHttpServletRequestBuilder asStaff(MockHttpServletRequestBuilder request) {
        return as("STAFF", request);
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    // --- who may call ----------------------------------------------------------------------------------------------

    @Test
    void aRequestThatIsNotSignedInIsRefused() throws Exception {
        mockMvc.perform(get(BASE)).andExpect(status().isUnauthorized());

        verifyNoInteractions(draftService);
    }

    @Test
    void aLearnerIsTurnedAwayFromEveryRouteWithAccessDenied() throws Exception {
        for (MockHttpServletRequestBuilder request : List.of(get(BASE), get(BASE + "/EXAM/new"),
                json(put(BASE + "/EXAM/new"), "{\"document\":{}}"), delete(BASE + "/EXAM/new"))) {
            mockMvc.perform(as("LEARNER", request)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }

        verifyNoInteractions(draftService);
    }

    @ParameterizedTest
    @ValueSource(strings = { "STAFF", "ADMIN" })
    void staffAndAdminAreLetIn(String role) throws Exception {
        mockMvc.perform(as(role, get(BASE))).andExpect(status().isOk());
    }

    // --- reading ---------------------------------------------------------------------------------------------------

    @Test
    void readingADraftAnswersItsVersionSavedAtAndDocument() throws Exception {
        when(draftService.find(DraftContentType.EXAM, content)).thenReturn(Optional.of(new AuthoringDraftResult(3,
                savedAt, JsonMapper.builder().build().readTree("{\"version\":7,\"metadata\":{\"title\":\"A\"}}"))));

        mockMvc.perform(asStaff(get(BASE + "/EXAM/{id}", content))).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(3))
                .andExpect(jsonPath("$.savedAt").value("2026-12-09T10:00:00Z"))
                .andExpect(jsonPath("$.document.version").value(7))
                .andExpect(jsonPath("$.document.metadata.title").value("A"));
    }

    @Test
    void noDraftIs204WithNoBody() throws Exception {
        when(draftService.find(DraftContentType.FLASHCARD_SET, content)).thenReturn(Optional.empty());

        mockMvc.perform(asStaff(get(BASE + "/FLASHCARD_SET/{id}", content))).andExpect(status().isNoContent())
                .andExpect(content().string(""));
    }

    @Test
    void newMeansContentNotCreatedYetAndReachesTheServiceAsNull() throws Exception {
        when(draftService.find(DraftContentType.DICTATION_LESSON, null)).thenReturn(Optional.empty());

        mockMvc.perform(asStaff(get(BASE + "/DICTATION_LESSON/new"))).andExpect(status().isNoContent());

        verify(draftService).find(DraftContentType.DICTATION_LESSON, null);
    }

    @Test
    void listingAnswersTheTypeContentIdAndSavedAtOfEachDraftWithNullForNewContent() throws Exception {
        when(draftService.listMine())
                .thenReturn(List.of(new AuthoringDraftSummaryResult(DraftContentType.EXAM, content, savedAt),
                        new AuthoringDraftSummaryResult(DraftContentType.FLASHCARD_SET, null, savedAt)));

        mockMvc.perform(asStaff(get(BASE))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].type").value("EXAM"))
                .andExpect(jsonPath("$[0].contentId").value(content.toString()))
                .andExpect(jsonPath("$[0].savedAt").value("2026-12-09T10:00:00Z"))
                .andExpect(jsonPath("$[1].type").value("FLASHCARD_SET"))
                .andExpect(jsonPath("$[1].contentId").doesNotExist());
    }

    // --- writing ---------------------------------------------------------------------------------------------------

    @Test
    void savingAnswersTheNewVersionAndSavedAt() throws Exception {
        when(draftService.save(any(), any(), any(), any())).thenReturn(new SavedAuthoringDraftResult(4, savedAt));

        mockMvc.perform(asStaff(json(put(BASE + "/EXAM/{id}", content), "{\"version\":3,\"document\":{\"a\":1}}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(4))
                .andExpect(jsonPath("$.savedAt").value("2026-12-09T10:00:00Z"));

        verify(draftService).save(DraftContentType.EXAM, content, 3L,
                JsonMapper.builder().build().readTree("{\"a\":1}"));
    }

    @Test
    void aMissingVersionReachesTheServiceAsNullAndNewAsANullContentId() throws Exception {
        when(draftService.save(any(), any(), any(), any())).thenReturn(new SavedAuthoringDraftResult(0, savedAt));

        mockMvc.perform(asStaff(json(put(BASE + "/EXAM/new"), "{\"document\":{}}"))).andExpect(status().isOk());

        verify(draftService).save(DraftContentType.EXAM, null, null, JsonMapper.builder().build().createObjectNode());
    }

    @Test
    void aConflictFromTheServiceIsA409WithItsCode() throws Exception {
        when(draftService.save(any(), any(), any(), any()))
                .thenThrow(new ConflictException("CONTENT_CHANGED", "Another tab changed this draft"));

        mockMvc.perform(asStaff(json(put(BASE + "/EXAM/new"), "{\"version\":1,\"document\":{}}")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONTENT_CHANGED"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "{}", "{\"version\":1}", "{\"version\":\"one\",\"document\":{}}", "not json" })
    void aBodyWithoutADocumentOrWithAMistypedVersionIsA400(String body) throws Exception {
        mockMvc.perform(asStaff(json(put(BASE + "/EXAM/new"), body))).andExpect(status().isBadRequest());

        verifyNoInteractions(draftService);
    }

    @Test
    void deletingAnswers204() throws Exception {
        mockMvc.perform(asStaff(delete(BASE + "/EXAM/{id}", content))).andExpect(status().isNoContent());
        mockMvc.perform(asStaff(delete(BASE + "/EXAM/new"))).andExpect(status().isNoContent());

        verify(draftService).delete(DraftContentType.EXAM, content);
        verify(draftService).delete(DraftContentType.EXAM, null);
    }

    // --- the path --------------------------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = { "QUIZ", "exam", "Exam", "FLASHCARD", "1" })
    void aTypeThatIsNotAContentTypeIsA400(String type) throws Exception {
        mockMvc.perform(asStaff(get(BASE + "/{type}/new", type))).andExpect(status().isBadRequest());
        mockMvc.perform(asStaff(json(put(BASE + "/{type}/new", type), "{\"document\":{}}")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(asStaff(delete(BASE + "/{type}/new", type))).andExpect(status().isBadRequest());

        verifyNoInteractions(draftService);
    }

    @ParameterizedTest
    @ValueSource(strings = { "NEW", "not-a-uuid", "123", "null" })
    void aContentIdThatIsNeitherAUuidNorNewIsA400(String contentId) throws Exception {
        mockMvc.perform(asStaff(get(BASE + "/EXAM/{id}", contentId))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AUTHORING_DRAFT_CONTENT_INVALID"));
        mockMvc.perform(asStaff(json(put(BASE + "/EXAM/{id}", contentId), "{\"document\":{}}")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(asStaff(delete(BASE + "/EXAM/{id}", contentId))).andExpect(status().isBadRequest());

        verifyNoInteractions(draftService);
    }
}
