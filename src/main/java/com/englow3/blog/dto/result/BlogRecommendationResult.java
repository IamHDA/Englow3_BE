package com.englow3.blog.dto.result;

import java.util.List;

import com.englow3.blog.entity.BlogRecommendationKind;

public record BlogRecommendationResult(BlogPostSummaryResult post, BlogRecommendationKind kind,
        List<BlogTagResult> matchedTags) {
}
