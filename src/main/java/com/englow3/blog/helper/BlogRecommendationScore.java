package com.englow3.blog.helper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.englow3.blog.dto.result.BlogTagResult;
import com.englow3.blog.entity.BlogCertificate;
import com.englow3.blog.entity.BlogLevel;
import com.englow3.blog.entity.BlogSkill;
import com.englow3.blog.entity.BlogTagKind;

public final class BlogRecommendationScore {

    public static final int CERTIFICATE_POINTS = 3;
    public static final int SKILL_POINTS = 2;
    public static final int SAME_LEVEL_POINTS = 2;
    public static final int NEXT_LEVEL_POINTS = 1;
    public static final int THRESHOLD = 2;

    private BlogRecommendationScore() {
    }

    public record Profile(BlogLevel level, BlogCertificate certificate, Set<BlogSkill> skills) {

        public boolean isEmpty() {
            return level == null && certificate == null && skills.isEmpty();
        }
    }

    public record Candidate(UUID postId, Instant createdAt, long likeCount, Collection<BlogTagResult> tags) {
    }

    public record Pick(UUID postId, int points, List<BlogTagResult> matchedTags) {
    }

    public static Profile profileOf(String currentLevel, String targetCertificate, Collection<String> targetSkills) {
        Set<BlogSkill> skills = targetSkills == null ? Set.of()
                : targetSkills.stream().map(name -> parse(BlogSkill.class, name)).flatMap(Optional::stream)
                        .collect(Collectors.toUnmodifiableSet());
        return new Profile(parse(BlogLevel.class, currentLevel).orElse(null),
                parse(BlogCertificate.class, targetCertificate).orElse(null), skills);
    }

    public static List<Pick> rank(Profile profile, Collection<Candidate> candidates, int limit) {
        Comparator<Scored> best = Comparator.comparingInt((Scored scored) -> scored.pick().points()).reversed()
                .thenComparing(Comparator.comparingLong((Scored scored) -> scored.candidate().likeCount()).reversed())
                .thenComparing(Comparator.comparing((Scored scored) -> scored.candidate().createdAt()).reversed())
                .thenComparing(scored -> scored.candidate().postId());
        return candidates.stream().map(candidate -> new Scored(candidate, score(profile, candidate)))
                .filter(scored -> scored.pick().points() >= THRESHOLD).sorted(best).limit(limit).map(Scored::pick)
                .toList();
    }

    private record Scored(Candidate candidate, Pick pick) {
    }

    public static Pick score(Profile profile, Candidate candidate) {
        int points = 0;
        List<BlogTagResult> matched = new ArrayList<>();

        // ------------- [1]. Same target certificate -------------
        if (profile.certificate() != null) {
            BlogTagResult certificate = new BlogTagResult(BlogTagKind.CERTIFICATE, profile.certificate().name());
            if (candidate.tags().contains(certificate)) {
                points += CERTIFICATE_POINTS;
                matched.add(certificate);
            }
        }

        // ------------- [2]. Any skill the learner is working on -------------
        List<BlogTagResult> skills = candidate.tags().stream().filter(tag -> tag.kind() == BlogTagKind.SKILL
                && profile.skills().stream().anyMatch(skill -> skill.name().equals(tag.value()))).toList();
        if (!skills.isEmpty()) {
            points += SKILL_POINTS;
            matched.addAll(skills);
        }

        // ------------- [3]. The learner's level counts most, the next level a little -------------
        if (profile.level() != null) {
            int bestLevelPoints = 0;
            BlogTagResult sameLevel = null;
            for (BlogTagResult tag : candidate.tags()) {
                if (tag.kind() != BlogTagKind.LEVEL) {
                    continue;
                }
                Optional<BlogLevel> level = parse(BlogLevel.class, tag.value());
                if (level.isEmpty()) {
                    continue;
                }
                int distance = Math.abs(level.get().ordinal() - profile.level().ordinal());
                if (distance == 0) {
                    bestLevelPoints = SAME_LEVEL_POINTS;
                    sameLevel = tag;
                } else if (distance == 1) {
                    bestLevelPoints = Math.max(bestLevelPoints, NEXT_LEVEL_POINTS);
                }
            }
            points += bestLevelPoints;
            if (sameLevel != null) {
                matched.add(sameLevel);
            }
        }

        // ------------- [4]. Score with the tags that matched, in display order -------------
        return new Pick(candidate.postId(), points, matched.stream().sorted(BlogTagResult.DISPLAY_ORDER).toList());
    }

    private static <E extends Enum<E>> Optional<E> parse(Class<E> type, String name) {
        if (name == null) {
            return Optional.empty();
        }
        return Arrays.stream(type.getEnumConstants()).filter(value -> value.name().equals(name)).findFirst();
    }
}
