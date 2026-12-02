package com.englow3.progress.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.progress.entity.DailyTaskKind;
import com.englow3.progress.helper.DailyPlan;
import com.englow3.roadmap.api.RoadmapTodayReader.TodayItem;

/** How a roadmap item becomes a daily-path candidate (D-EXAM-1 step 5d). */
class DailyPathServiceImplTest {

    private final UUID exam = UUID.randomUUID();
    private final UUID part = UUID.randomUUID();

    @Test
    void anExamPartIsAWritingOrSpeakingNodeOfItsPaperWithItsPart() {
        var writing = DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("EXAM_PART", part, exam, "Mock - Task 1", "WRITING", 0, 100));
        var speaking = DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("EXAM_PART", part, exam, "Mock - Part 1", "SPEAKING", 0, 100));

        assertThat(writing).hasValueSatisfying(candidate -> {
            assertThat(candidate.kind()).isEqualTo(DailyTaskKind.WRITING);
            assertThat(candidate.targetId()).isEqualTo(exam);
            assertThat(candidate.partId()).isEqualTo(part);
            assertThat(candidate.completionPercent()).isNull();
        });
        assertThat(speaking.orElseThrow().kind()).isEqualTo(DailyTaskKind.SPEAKING);
    }

    @Test
    void anExamPartIsTheSameNodeAsTheDailyPathsOwnSuggestionOfThatPart() {
        var roadmapItem = DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("EXAM_PART", part, exam, "Mock - Task 1", "WRITING", 0, 100))
                .orElseThrow();
        var suggestion = new DailyPlan.Finished(DailyTaskKind.WRITING, exam, "Mock - Task 1", 1, null, part);

        var nodes = DailyPlan.buildInPlanOrder(java.util.List.of(suggestion), java.util.List.of(roadmapItem));

        assertThat(nodes).hasSize(1);
        assertThat(nodes.getFirst().status()).isEqualTo(com.englow3.progress.entity.DailyTaskStatus.CURRENT);
        assertThat(nodes.getFirst().partId()).isEqualTo(part);
    }

    @Test
    void otherKindsKeepTheirContentIdAndHaveNoPart() {
        UUID quiz = UUID.randomUUID();

        var candidate = DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("QUIZ", quiz, null, "Tenses", "GRAMMAR", 40, 80)).orElseThrow();

        assertThat(candidate.kind()).isEqualTo(DailyTaskKind.QUIZ);
        assertThat(candidate.targetId()).isEqualTo(quiz);
        assertThat(candidate.partId()).isNull();
        assertThat(candidate.completionPercent()).isEqualTo(40);
    }

    @Test
    void aLegacyTaskOrAPartWithoutAPaperGivesNoNode() {
        assertThat(DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("ASSESSMENT_TASK", part, null, "Bài viết", "WRITING", 0, 100)))
                        .isEmpty();
        assertThat(DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("EXAM_PART", part, null, "Mock - Task 1", "WRITING", 0, 100)))
                        .isEmpty();
    }
}
