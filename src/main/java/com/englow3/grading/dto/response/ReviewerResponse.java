package com.englow3.grading.dto.response;

import java.util.UUID;

import com.englow3.user.api.UserDirectory;

public record ReviewerResponse(UUID id, String displayName) {

    public static ReviewerResponse from(UserDirectory.StaffMember member) {
        return new ReviewerResponse(member.id(), member.displayName());
    }
}
