package com.englow3.progress.helper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.englow3.progress.entity.DailyTaskKind;
import com.englow3.progress.entity.DailyTaskStatus;

public final class DailyPlan {

    private DailyPlan() {
    }

    public record Candidate(DailyTaskKind kind, UUID targetId, String title, long unitsRemaining, long unitsDoneToday,
            Integer completionPercent, UUID partId) {
        public Candidate(DailyTaskKind kind, UUID targetId, String title, long unitsRemaining, long unitsDoneToday,
                Integer completionPercent) {
            this(kind, targetId, title, unitsRemaining, unitsDoneToday, completionPercent, null);
        }
    }

    public record Finished(DailyTaskKind kind, UUID targetId, String title, long unitsDoneToday,
            Integer completionPercent, UUID partId) {
        public Finished(DailyTaskKind kind, UUID targetId, String title, long unitsDoneToday,
                Integer completionPercent) {
            this(kind, targetId, title, unitsDoneToday, completionPercent, null);
        }
    }

    public record Node(DailyTaskKind kind, DailyTaskStatus status, UUID targetId, UUID partId, String title, int order,
            long unitsRemaining, long unitsDoneToday, Integer completionPercent, long xpReward) {
    }

    static final List<DailyTaskKind> KIND_ORDER = List.of(DailyTaskKind.FLASHCARD_REVIEW, DailyTaskKind.DICTATION,
            DailyTaskKind.WRITING, DailyTaskKind.SPEAKING, DailyTaskKind.MILESTONE);

    public static List<Node> build(List<Finished> finished, List<Candidate> candidates) {
        List<Candidate> ordered = new ArrayList<>(candidates);
        ordered.sort(Comparator.comparingInt(candidate -> KIND_ORDER.indexOf(candidate.kind())));
        return nodes(finished, ordered);
    }

    public static List<Node> buildInPlanOrder(List<Finished> finished, List<Candidate> candidates) {
        Set<String> seen = new HashSet<>();
        List<Candidate> ordered = candidates.stream()
                .filter(candidate -> seen.add(key(candidate.kind(), candidate.targetId(), candidate.partId())))
                .toList();
        return nodes(finished, ordered);
    }

    private static List<Node> nodes(List<Finished> finished, List<Candidate> ordered) {

        // ------------- [1]. Remember which tasks are still outstanding -------------
        Set<String> outstanding = new HashSet<>();
        for (Candidate candidate : ordered) {
            outstanding.add(key(candidate.kind(), candidate.targetId(), candidate.partId()));
        }

        // ------------- [2]. Finished tasks come first, unless they are still outstanding -------------
        List<Node> nodes = new ArrayList<>();
        int order = 1;

        for (Finished done : finished) {
            if (outstanding.contains(key(done.kind(), done.targetId(), done.partId()))) {
                continue;
            }
            nodes.add(new Node(done.kind(), DailyTaskStatus.COMPLETED, done.targetId(), done.partId(), done.title(),
                    order++, 0, done.unitsDoneToday(), done.completionPercent(), 0));
        }

        // ------------- [3]. The first outstanding task is current, the rest are upcoming -------------
        for (int i = 0; i < ordered.size(); i++) {
            Candidate candidate = ordered.get(i);
            DailyTaskStatus status = i == 0 ? DailyTaskStatus.CURRENT : DailyTaskStatus.UPCOMING;
            nodes.add(new Node(candidate.kind(), status, candidate.targetId(), candidate.partId(), candidate.title(),
                    order++, candidate.unitsRemaining(), candidate.unitsDoneToday(), candidate.completionPercent(),
                    xpFor(candidate.kind(), candidate.unitsRemaining())));
        }

        return nodes;
    }

    static long xpFor(DailyTaskKind kind, long unitsRemaining) {
        return switch (kind) {
            case FLASHCARD_REVIEW -> unitsRemaining * ExperiencePoints.FLASHCARD_REVIEW_XP;
            case DICTATION -> unitsRemaining * ExperiencePoints.DICTATION_SENTENCE_XP;
            case WRITING, SPEAKING -> ExperiencePoints.PRODUCTIVE_ATTEMPT_XP;
            case MILESTONE -> ExperiencePoints.EXAM_ATTEMPT_XP;
        };
    }

    private static String key(DailyTaskKind kind, UUID targetId, UUID partId) {
        return kind.name() + ":" + targetId + ":" + partId;
    }
}
