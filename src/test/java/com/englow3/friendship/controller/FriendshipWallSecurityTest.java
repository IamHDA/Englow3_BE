package com.englow3.friendship.controller;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.englow3.config.SecurityConfig;
import com.englow3.friendship.dto.result.RelationshipResult;
import com.englow3.friendship.dto.result.UserWallResult;
import com.englow3.friendship.dto.result.WallProfileResult;
import com.englow3.friendship.entity.RelationshipStatus;
import com.englow3.friendship.service.FriendshipService;
import com.englow3.user.api.UserDirectory;

/** The wall is for signed-in callers, like every other {@code /api/friends} route, and its JSON keeps its nulls. */
@WebMvcTest(controllers = FriendshipController.class, properties = { "SUPABASE_ISSUER_URI=https://issuer.example.test",
        "SUPABASE_JWKS_URI=https://issuer.example.test/jwks" })
@Import(SecurityConfig.class)
class FriendshipWallSecurityTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    @Autowired
    MockMvc mvc;
    @MockitoBean
    FriendshipService friendshipService;
    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    UserDirectory userDirectory;

    @Test
    void anonymousCannotReadAWall() throws Exception {
        mvc.perform(get("/api/friends/users/{userId}/wall", ACCOUNT)).andExpect(status().isUnauthorized());

        verifyNoInteractions(friendshipService);
    }

    @Test
    void aSignedInCallerGetsTheRelationshipTheCountAndTheProfileInOneAnswer() throws Exception {
        when(friendshipService.wall(ACCOUNT)).thenReturn(new UserWallResult(ACCOUNT,
                new RelationshipResult(ACCOUNT, RelationshipStatus.NONE, null), 7L, new WallProfileResult(ACCOUNT,
                        "Bao", "/avatars/fox.svg", null, false, Instant.parse("2026-01-02T03:04:05Z"))));

        mvc.perform(get("/api/friends/users/{userId}/wall", ACCOUNT).with(user("learner").roles("LEARNER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.userId").value(ACCOUNT.toString()))
                .andExpect(jsonPath("$.relationship.userId").value(ACCOUNT.toString()))
                .andExpect(jsonPath("$.relationship.relationship").value("NONE"))
                .andExpect(jsonPath("$.relationship.requestId").value((Object) null))
                .andExpect(jsonPath("$.friendCount").value(7)).andExpect(jsonPath("$.profile.displayName").value("Bao"))
                .andExpect(jsonPath("$.profile.avatarUrl").value("/avatars/fox.svg"))
                .andExpect(jsonPath("$.profile.bannerUrl").value((Object) null))
                .andExpect(jsonPath("$.profile.staff").value(false)).andExpect(jsonPath("$.profile.joinedAt").exists());
    }

    @Test
    void theCountIsAnExplicitNullWhereTheRelationshipIsNotApplicable() throws Exception {
        when(friendshipService.wall(ACCOUNT)).thenReturn(new UserWallResult(ACCOUNT,
                new RelationshipResult(ACCOUNT, RelationshipStatus.NOT_APPLICABLE, null), null,
                new WallProfileResult(ACCOUNT, "Staff", null, null, true, Instant.parse("2026-01-02T03:04:05Z"))));

        mvc.perform(get("/api/friends/users/{userId}/wall", ACCOUNT).with(user("learner").roles("LEARNER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.relationship.relationship").value("NOT_APPLICABLE"))
                .andExpect(jsonPath("$.friendCount").hasJsonPath()).andExpect(jsonPath("$.friendCount").isEmpty())
                .andExpect(jsonPath("$.profile.staff").value(true));
    }
}
