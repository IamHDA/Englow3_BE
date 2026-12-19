package com.englow3.blog.dto.projection;

import java.util.UUID;

import com.englow3.blog.entity.BlogCertificate;
import com.englow3.blog.entity.BlogLevel;
import com.englow3.blog.entity.BlogPostSort;
import com.englow3.blog.entity.BlogSkill;

public record PostListFilter(UUID viewerId, String titleTerm, BlogSkill skill, BlogLevel level,
        BlogCertificate certificate, UUID authorId, BlogPostSort sort, int limit, int offset) {

    public boolean includesEveryStatus() {
        return authorId != null && authorId.equals(viewerId);
    }
}
