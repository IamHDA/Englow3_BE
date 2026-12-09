package com.englow3.blog.dto.response;

import java.util.List;

import com.englow3.blog.dto.result.BlogRecommendationResult;

public record BlogRecommendationResponse(BlogPostSummaryResponse post, Reason reason) {

    public record Reason(String kind, List<BlogTagResponse> matchedTags) {
    }

    public static BlogRecommendationResponse from(BlogRecommendationResult result) {
        return new BlogRecommendationResponse(BlogPostSummaryResponse.from(result.post()),
                new Reason(result.kind().name(), result.matchedTags().stream().map(BlogTagResponse::from).toList()));
    }
}
