package com.englow3.progress.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.progress.entity.DailyTaskKind;
import com.englow3.progress.entity.DailyTaskStatus;
import com.englow3.progress.helper.DailyPlan;
import com.englow3.progress.helper.ExperiencePoints;
import com.englow3.progress.query.DailyPathQuery;
import com.englow3.roadmap.api.RoadmapTodayReader.TodayItem;

/** How a roadmap item becomes a daily-path candidate (D-EXAM-1 step 5d), and today's work a finished node. */
class DailyPathServiceImplTest {

    private final UUID exam = UUID.randomUUID();
    private final UUID part = UUID.randomUUID();

    @Test
    void anExamPartIsAWritingOrSpeakingNodeOfItsPaperWithItsPart() {
        var writing = DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("EXAM_PART", part, exam, "Mock - Task 1", "WRITING", 0, 100), Map.of());
        var speaking = DailyPathServiceImpl.roadmapCandidate(
                new TodayItem("EXAM_PART", part, exam, "Mock - Part 1", "SPEAKING", 0, 100), Map.of());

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
                .roadmapCandidate(new TodayItem("EXAM_PART", part, exam, "Mock - Task 1", "WRITING", 0, 100), Map.of())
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
                .roadmapCandidate(new TodayItem("QUIZ", quiz, null, "Tenses", "GRAMMAR", 40, 80), Map.of())
                .orElseThrow();

        assertThat(candidate.kind()).isEqualTo(DailyTaskKind.QUIZ);
        assertThat(candidate.targetId()).isEqualTo(quiz);
        assertThat(candidate.partId()).isNull();
        assertThat(candidate.completionPercent()).isEqualTo(40);
    }

    @Test
    void aPartWithoutAPaperGivesNoNode() {
        assertThat(DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("EXAM_PART", part, null, "Mock - Task 1", "WRITING", 0, 100), Map.of()))
                        .isEmpty();
    }

    @Test
    void aSpeakingPromptIsAPronunciationNodeAndATranslationSetATranslationNode() {
        UUID prompt = UUID.randomUUID();
        UUID set = UUID.randomUUID();

        var pronunciation = DailyPathServiceImpl.roadmapCandidate(
                new TodayItem("SPEAKING_PROMPT", prompt, null, "Ship or sheep", "PRONUNCIATION", 0, 80), Map.of())
                .orElseThrow();
        var translation = DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("TRANSLATION_SET", set, null, "At the market", "WRITING", 25, 100),
                        Map.of(set, 6L))
                .orElseThrow();

        assertThat(pronunciation.kind()).isEqualTo(DailyTaskKind.PRONUNCIATION);
        assertThat(pronunciation.targetId()).isEqualTo(prompt);
        assertThat(translation.kind()).isEqualTo(DailyTaskKind.TRANSLATION);
        assertThat(translation.targetId()).isEqualTo(set);
        assertThat(translation.partId()).isNull();
        assertThat(translation.completionPercent()).isEqualTo(25);
        assertThat(translation.unitsRemaining()).as("sentences not yet translated").isEqualTo(6);
    }

    /** What a translation node advertises is what translating its remaining sentences pays. */
    @Test
    void aTranslationNodeAdvertisesItsRemainingSentences() {
        UUID set = UUID.randomUUID();
        var candidate = DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("TRANSLATION_SET", set, null, "At the market", "WRITING", 25, 100),
                        Map.of(set, 6L))
                .orElseThrow();

        var node = DailyPlan.buildInPlanOrder(List.of(), List.of(candidate)).getFirst();

        assertThat(node.xpReward()).isEqualTo(6L * ExperiencePoints.TRANSLATION_SENTENCE_XP);
    }

    @Test
    void anUnknownKindGivesNoNode() {
        assertThat(DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("SOMETHING_NEW", UUID.randomUUID(), null, "?", null, 0, 100), Map.of()))
                        .isEmpty();
    }

    /**
     * A prompt assessed today and a translation set worked on today are finished nodes with today's best, and a roadmap
     * candidate for the same target replaces them rather than listing the target twice.
     */
    @Test
    void promptsAndTranslationSetsDoneTodayAreFinishedNodesUnlessStillScheduled() {
        UUID prompt = UUID.randomUUID();
        UUID set = UUID.randomUUID();
        UUID otherSet = UUID.randomUUID();
        var today = new DailyPathServiceImpl.Today(List.of(), List.of(), List.of(),
                List.of(new DailyPathQuery.AssessedPrompt(prompt, "Ship or sheep", 3, 72)),
                List.of(new DailyPathQuery.TranslatedSet(set, "At the market", 4, 81),
                        new DailyPathQuery.TranslatedSet(otherSet, "At work", 2, 90)));

        var finished = DailyPathServiceImpl.finishedToday(today);
        assertThat(finished).extracting(DailyPlan.Finished::kind).containsExactly(DailyTaskKind.PRONUNCIATION,
                DailyTaskKind.TRANSLATION, DailyTaskKind.TRANSLATION);
        assertThat(finished.getFirst().completionPercent()).isEqualTo(72);
        assertThat(finished.getFirst().unitsDoneToday()).as("one prompt, however many takes").isEqualTo(1);
        assertThat(finished.get(1).unitsDoneToday()).as("sentences translated today").isEqualTo(4);

        var stillScheduled = DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("TRANSLATION_SET", otherSet, null, "At work", "WRITING", 40, 100),
                        Map.of(otherSet, 3L))
                .orElseThrow();
        var nodes = DailyPlan.buildInPlanOrder(finished, List.of(stillScheduled));

        assertThat(nodes).extracting(DailyPlan.Node::targetId).containsExactly(prompt, set, otherSet);
        assertThat(nodes).extracting(DailyPlan.Node::status).containsExactly(DailyTaskStatus.COMPLETED,
                DailyTaskStatus.COMPLETED, DailyTaskStatus.CURRENT);
    }
}
