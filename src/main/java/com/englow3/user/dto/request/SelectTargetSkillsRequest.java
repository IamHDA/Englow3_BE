package com.englow3.user.dto.request;

import java.util.Set;

import jakarta.validation.constraints.NotNull;

import com.englow3.user.entity.TargetSkill;

public record SelectTargetSkillsRequest(@NotNull Set<@NotNull TargetSkill> skills) {
}
