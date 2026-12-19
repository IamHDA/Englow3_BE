package com.englow3.blog.dto.command;

import java.util.List;

import com.englow3.blog.entity.BlogTagKind;

public record SavePostCommand(String title, String body, List<Tag> tags, Long expectedVersion) {

    public record Tag(BlogTagKind kind, String value) {
    }
}
