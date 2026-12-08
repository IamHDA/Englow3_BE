package com.englow3.roadmap.helper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.entity.RoadmapContentKind;
import com.englow3.roadmap.entity.RoadmapGoalType;
import com.englow3.roadmap.helper.RoadmapPlan.Candidate;
import com.englow3.roadmap.helper.RoadmapPlan.Context;
import com.englow3.roadmap.helper.RoadmapPlan.MockPaper;
import com.englow3.roadmap.helper.RoadmapPlan.ProposedItem;
import com.englow3.roadmap.helper.RoadmapPlan.ProposedMilestone;
import com.englow3.roadmap.helper.RoadmapPlan.ProposedStage;
import com.englow3.shared.error.BadRequestException;
import tools.jackson.databind.JsonNode;
import java.time.format.DateTimeParseException;

public final class RoadmapPlanValidator {

    static final int MAX_STAGES = 12;
    static final int MAX_ITEMS_PER_STAGE = 40;
    static final int MAX_PLAN_DAYS = 730;

    private RoadmapPlanValidator() {
    }

    public static List<ProposedStage> validate(JsonNode proposal, Context context) {
        // ------------- [1]. Between one and the maximum number of stages -------------
        JsonNode stagesNode = proposal.path("stages");
        if (!stagesNode.isArray() || stagesNode.isEmpty() || stagesNode.size() > MAX_STAGES) {
            throw invalid("the plan needs between 1 and %d stages".formatted(MAX_STAGES));
        }
        // ------------- [2]. What the model was allowed to choose from, and the learner's weekly time -------------
        Map<UUID, Candidate> candidates = context.candidates().stream()
                .collect(Collectors.toMap(Candidate::id, Function.identity(), (a, b) -> a));
        Map<UUID, MockPaper> papers = context.mockPapers().stream()
                .collect(Collectors.toMap(MockPaper::id, Function.identity(), (a, b) -> a));
        BigDecimal scoreCeiling = scoreCeiling(context.targetCertificate());
        int weeklyMinutes = context.dailyMinutes() * 7;

        // ------------- [3]. Each stage picks up where the last ended, in level and in date -------------
        List<ProposedStage> stages = new ArrayList<>();
        CefrLevel expectedFrom = context.startLevel();
        LocalDate earliestStart = context.today();
        BigDecimal lastScore = context.minimumScore() == null ? BigDecimal.ZERO : context.minimumScore();
        for (JsonNode node : stagesNode) {
            int position = stages.size() + 1;
            CefrLevel from = level(node.path("fromLevel"), "stage %d fromLevel".formatted(position));
            CefrLevel to = level(node.path("toLevel"), "stage %d toLevel".formatted(position));
            if (from != expectedFrom) {
                throw invalid("stage %d starts at %s, expected %s".formatted(position, from, expectedFrom));
            }
            if (to.compareTo(from) < 0) {
                throw invalid("stage %d goes down a level".formatted(position));
            }
            LocalDate start = date(node.path("plannedStart"), "stage %d plannedStart".formatted(position));
            LocalDate end = date(node.path("plannedEnd"), "stage %d plannedEnd".formatted(position));
            if (start.isBefore(earliestStart)) {
                throw invalid("stage %d starts %s, before %s".formatted(position, start, earliestStart));
            }
            if (end.isBefore(start)) {
                throw invalid("stage %d ends before it starts".formatted(position));
            }
            if (context.targetDate() != null && end.isAfter(context.targetDate())) {
                throw invalid("stage %d ends after the target date".formatted(position));
            }
            if (ChronoUnit.DAYS.between(context.today(), end) > MAX_PLAN_DAYS) {
                throw invalid("stage %d ends more than two years away".formatted(position));
            }
            int weeks = (int) ((ChronoUnit.DAYS.between(start, end) + 7) / 7);

            // ------------- [4]. Its items and milestone, the score never lower than the stage before -------------
            List<ProposedItem> items = items(node.path("items"), position, weeks, candidates, weeklyMinutes);
            ProposedMilestone milestone = milestone(node.path("milestone"), position, to, context, papers, scoreCeiling,
                    lastScore);
            if (milestone.requiredScore() != null) {
                lastScore = milestone.requiredScore();
            }
            stages.add(new ProposedStage(text(node.path("title"), 200), text(node.path("summary"), 2000), from, to,
                    skills(node.path("focusSkills")), start, end, items, milestone));
            expectedFrom = to;
            earliestStart = end.plusDays(1);
        }

        // ------------- [5]. The last stage reaches the goal -------------
        if (context.goalType() == RoadmapGoalType.LEVEL && expectedFrom != context.targetLevel()) {
            throw invalid("the last stage ends at %s, not the goal %s".formatted(expectedFrom, context.targetLevel()));
        }
        if (context.goalType() == RoadmapGoalType.CERTIFICATE && lastScore.compareTo(context.targetScore()) < 0) {
            throw invalid(
                    "the last milestone asks for %s, below the goal %s".formatted(lastScore, context.targetScore()));
        }
        return stages;
    }

    private static List<ProposedItem> items(JsonNode node, int position, int weeks, Map<UUID, Candidate> candidates,
            int weeklyMinutes) {
        // ------------- [1]. Between one and the maximum number of items -------------
        if (!node.isArray() || node.isEmpty() || node.size() > MAX_ITEMS_PER_STAGE) {
            throw invalid("stage %d needs between 1 and %d items".formatted(position, MAX_ITEMS_PER_STAGE));
        }
        List<ProposedItem> items = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        Map<Integer, Integer> minutesByWeek = new HashMap<>();
        // ------------- [2]. Each item is offered content, once, in a week of the stage, with a sane target
        // -------------
        for (JsonNode item : node) {
            UUID contentId = uuid(item.path("contentId"), "stage %d item contentId".formatted(position));
            Candidate candidate = candidates.get(contentId);
            RoadmapContentKind kind = kind(item.path("kind"));
            if (candidate == null || candidate.kind() != kind) {
                throw invalid("stage %d schedules content that was not offered: %s".formatted(position, contentId));
            }
            if (!seen.add(contentId)) {
                throw invalid("stage %d schedules the same content twice".formatted(position));
            }
            int week = item.path("plannedWeek").asInt(1);
            if (week < 1 || week > weeks) {
                throw invalid("stage %d puts an item in week %d of %d".formatted(position, week, weeks));
            }
            int target = item.path("targetPercent").asInt(80);
            if (target < 1 || target > 100) {
                throw invalid("stage %d has a target outside 1-100%%".formatted(position));
            }
            // ------------- [3]. No week asks for more minutes than the learner has -------------
            int minutes = minutesByWeek.merge(week, candidate.estimatedMinutes(), Integer::sum);
            if (minutes > weeklyMinutes) {
                throw invalid("stage %d week %d needs %d minutes, more than %d available".formatted(position, week,
                        minutes, weeklyMinutes));
            }
            // ------------- [4]. Keep the item with the catalogue's own title and duration -------------
            items.add(new ProposedItem(kind, contentId, candidate.title(), candidate.skill(),
                    item.path("required").asBoolean(true), target, week, candidate.estimatedMinutes()));
        }
        return items;
    }

    private static ProposedMilestone milestone(JsonNode node, int position, CefrLevel to, Context context,
            Map<UUID, MockPaper> papers, BigDecimal scoreCeiling, BigDecimal lastScore) {
        // ------------- [1]. Every stage has a milestone; a level goal's milestone is the stage's level -------------
        if (!node.isObject()) {
            throw invalid("stage %d has no milestone".formatted(position));
        }
        if (context.goalType() == RoadmapGoalType.LEVEL) {
            return new ProposedMilestone(null, null, to);
        }
        // ------------- [2]. A certificate goal's milestone is an offered paper -------------
        UUID examId = uuid(node.path("examId"), "stage %d milestone examId".formatted(position));
        if (!papers.containsKey(examId)) {
            throw invalid("stage %d milestone is a paper that was not offered".formatted(position));
        }
        // ------------- [3]. with a score on the scale, never below the stage before -------------
        JsonNode scoreNode = node.path("requiredScore");
        if (!scoreNode.isNumber()) {
            throw invalid("stage %d milestone has no score".formatted(position));
        }
        BigDecimal score = scoreNode.decimalValue().stripTrailingZeros();
        if (score.signum() <= 0 || score.compareTo(scoreCeiling) > 0) {
            throw invalid("stage %d milestone score %s is off the scale".formatted(position, score));
        }
        if (score.compareTo(lastScore) < 0) {
            throw invalid("stage %d milestone asks for less than the stage before".formatted(position));
        }
        return new ProposedMilestone(examId, score, null);
    }

    static BigDecimal scoreCeiling(String certificate) {
        return "TOEIC".equals(certificate) ? BigDecimal.valueOf(990) : BigDecimal.valueOf(9);
    }

    private static List<String> skills(JsonNode node) {
        List<String> skills = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode skill : node) {
                String value = skill.asString("").strip().toUpperCase(Locale.ROOT);
                if (value.matches("[A-Z_]{2,30}") && !skills.contains(value)) {
                    skills.add(value);
                }
            }
        }
        return skills.size() > 6 ? skills.subList(0, 6) : skills;
    }

    private static RoadmapContentKind kind(JsonNode node) {
        try {
            return RoadmapContentKind.valueOf(node.asString(""));
        } catch (IllegalArgumentException unknown) {
            throw invalid("unknown content kind " + node.asString(""));
        }
    }

    private static CefrLevel level(JsonNode node, String field) {
        return CefrLevel.parse(node.asString(null)).orElseThrow(() -> invalid(field + " is not a CEFR level"));
    }

    private static LocalDate date(JsonNode node, String field) {
        try {
            return LocalDate.parse(node.asString(""));
        } catch (DateTimeParseException bad) {
            throw invalid(field + " is not a date");
        }
    }

    private static UUID uuid(JsonNode node, String field) {
        try {
            return UUID.fromString(node.asString(""));
        } catch (IllegalArgumentException bad) {
            throw invalid(field + " is not an id");
        }
    }

    private static String text(JsonNode node, int max) {
        String value = node.asString("").strip();
        return value.length() > max ? value.substring(0, max) : value;
    }

    private static BadRequestException invalid(String rule) {
        return new BadRequestException("ROADMAP_PLAN_INVALID", "The proposed roadmap was refused: " + rule);
    }
}
