package com.englow3.user.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ChooseAvatarRequest(@NotBlank @Size(max = 40) String preset) {
}
