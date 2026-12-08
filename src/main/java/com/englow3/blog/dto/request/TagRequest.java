package com.englow3.blog.dto.request;

import com.englow3.blog.dto.command.SavePostCommand;
import com.englow3.blog.entity.BlogTagKind;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record TagRequest(@NotNull BlogTagKind kind, @NotBlank @Size(max = 30) String value) {

    SavePostCommand.Tag toCommand() {
        return new SavePostCommand.Tag(kind, value);
    }
}
