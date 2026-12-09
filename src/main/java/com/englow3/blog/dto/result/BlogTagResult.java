package com.englow3.blog.dto.result;

import java.util.Comparator;

import com.englow3.blog.entity.BlogTagKind;

public record BlogTagResult(BlogTagKind kind, String value) {

    public static final Comparator<BlogTagResult> DISPLAY_ORDER = Comparator.comparing(BlogTagResult::kind)
            .thenComparing(BlogTagResult::value);
}
