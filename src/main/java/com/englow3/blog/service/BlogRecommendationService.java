package com.englow3.blog.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.blog.dto.projection.PostSummaryRow;
import com.englow3.blog.dto.projection.PostTagRow;
import com.englow3.blog.dto.projection.RecommendationCandidate;
import com.englow3.blog.dto.projection.RecommendationFilter;
import com.englow3.blog.dto.result.BlogPostSummaryResult;
import com.englow3.blog.dto.result.BlogRecommendationResult;
import com.englow3.blog.dto.result.BlogTagResult;
import com.englow3.blog.entity.BlogRecommendationKind;
import com.englow3.blog.helper.BlogRecommendationScore;
import com.englow3.blog.helper.BlogRecommendationScore.Candidate;
import com.englow3.blog.helper.BlogRecommendationScore.Pick;
import com.englow3.blog.helper.BlogRecommendationScore.Profile;
import com.englow3.blog.query.BlogPostListQuery;
import com.englow3.blog.query.BlogRecommendationQuery;
import com.englow3.user.api.LearnerGoalReader;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class BlogRecommendationService {

    static final int MAX_LIMIT = 10;

    static final Duration PROFILE_WINDOW = Duration.ofDays(90);
    static final Duration POPULAR_WINDOW = Duration.ofDays(7);
    static final int MAX_CANDIDATES = 500;

    private final UserDirectory userDirectory;
    private final LearnerGoalReader goalReader;
    private final BlogRecommendationQuery recommendationQuery;
    private final BlogPostListQuery listQuery;
    private final BlogPostSummaries summaries;
    private final Clock clock;

    private record Chosen(UUID postId, BlogRecommendationKind kind, List<BlogTagResult> matchedTags) {
    }

    @Transactional(readOnly = true)
    public List<BlogRecommendationResult> recommend(int limit) {
        // ------------- [1]. Page size and the reader -------------
        UUID me = userDirectory.requireCurrentUserId();
        int size = Math.max(1, Math.min(limit, MAX_LIMIT));
        Instant now = Instant.now(clock);
        RecommendationFilter filter = new RecommendationFilter(me);

        // ------------- [2]. Posts matching the reader's goals first, then this week's popular ones, then the latest
        // -------------
        List<Chosen> chosen = new ArrayList<>(byProfile(me, filter, now, size));
        if (chosen.size() < size) {
            fill(chosen, recommendationQuery.likedSince(filter, now.minus(POPULAR_WINDOW), size),
                    BlogRecommendationKind.POPULAR_THIS_WEEK, size);
        }
        if (chosen.size() < size) {
            fill(chosen, recommendationQuery.latest(filter, size), BlogRecommendationKind.LATEST, size);
        }
        return results(me, chosen);
    }

    private static void fill(List<Chosen> chosen, List<UUID> postIds, BlogRecommendationKind kind, int size) {
        Set<UUID> taken = chosen.stream().map(Chosen::postId).collect(Collectors.toSet());
        for (UUID postId : postIds) {
            if (chosen.size() >= size) {
                return;
            }
            if (taken.add(postId)) {
                chosen.add(new Chosen(postId, kind, List.of()));
            }
        }
    }

    private List<Chosen> byProfile(UUID me, RecommendationFilter filter, Instant now, int size) {
        // ------------- [1]. The reader's declared goals; without any, nothing to match -------------
        Optional<Profile> profile = goalReader.read(me).map(goal -> BlogRecommendationScore
                .profileOf(goal.currentLevel(), goal.targetCertificate(), goal.targetSkills()))
                .filter(declared -> !declared.isEmpty());
        if (profile.isEmpty()) {
            return List.of();
        }

        // ------------- [2]. Recent posts with their tags -------------
        List<RecommendationCandidate> candidates = recommendationQuery.candidates(filter, now.minus(PROFILE_WINDOW),
                MAX_CANDIDATES);
        Map<UUID, List<BlogTagResult>> tags = listQuery
                .tagsOf(candidates.stream().map(RecommendationCandidate::postId).collect(Collectors.toSet())).stream()
                .collect(Collectors.groupingBy(PostTagRow::postId,
                        Collectors.mapping(row -> new BlogTagResult(row.kind(), row.value()), Collectors.toList())));
        List<Candidate> weighed = candidates.stream().map(candidate -> new Candidate(candidate.postId(),
                candidate.createdAt(), candidate.likeCount(), tags.getOrDefault(candidate.postId(), List.of())))
                .toList();

        // ------------- [3]. Rank them against the goals -------------
        return BlogRecommendationScore.rank(profile.get(), weighed, size).stream()
                .map((Pick pick) -> new Chosen(pick.postId(), BlogRecommendationKind.PROFILE, pick.matchedTags()))
                .toList();
    }

    private List<BlogRecommendationResult> results(UUID me, List<Chosen> chosen) {
        if (chosen.isEmpty()) {
            return List.of();
        }
        Set<UUID> ids = chosen.stream().map(Chosen::postId).collect(Collectors.toSet());
        List<PostSummaryRow> rows = listQuery.rowsOf(ids, me);
        Map<UUID, BlogPostSummaryResult> posts = summaries.of(rows).stream()
                .collect(Collectors.toMap(BlogPostSummaryResult::id, Function.identity()));
        return chosen.stream().filter(pick -> posts.containsKey(pick.postId()))
                .map(pick -> new BlogRecommendationResult(posts.get(pick.postId()), pick.kind(), pick.matchedTags()))
                .toList();
    }
}
