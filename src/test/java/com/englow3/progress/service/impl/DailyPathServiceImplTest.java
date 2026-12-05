package com.englow3.progress.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.progress.entity.DailyTaskKind;
import com.englow3.progress.entity.DailyTaskStatus;
import com.englow3.progress.helper.DailyPlan;
import com.englow3.progress.query.DailyPathQuery;
import com.englow3.roadmap.api.RoadmapTodayReader.TodayItem;

/** How a roadmap item becomes a daily-path candidate (D-EXAM-1 step 5d), and today's work a finished node. */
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
    void aPartWithoutAPaperGivesNoNode() {
        assertThat(DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("EXAM_PART", part, null, "Mock - Task 1", "WRITING", 0, 100)))
                        .isEmpty();
    }

    @Test
    void anUnknownKindGivesNoNode() {
        assertThat(DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("SOMETHING_NEW", UUID.randomUUID(), null, "?", null, 0, 100)))
                        .isEmpty();
    }

    /**
     * A quiz attempted twice today is one finished node with the better score, and a roadmap candidate for the same
     * quiz replaces it rather than listing the quiz twice.
     */
    @Test
    void workDoneTodayIsFinishedNodesUnlessStillScheduled() {
        UUID set = UUID.randomUUID();
        UUID lesson = UUID.randomUUID();
        UUID quiz = UUID.randomUUID();
        var today = new DailyPathServiceImpl.Today(List.of(new DailyPathQuery.StudiedSet(set, "Travel", 12, 75)),
                List.of(new DailyPathQuery.PractisedLesson(lesson, "At the airport", 8, 90)),
                List.of(new DailyPathQuery.AttemptedQuiz(quiz, "Tenses", 60),
                        new DailyPathQuery.AttemptedQuiz(quiz, "Tenses", 85)));

        var finished = DailyPathServiceImpl.finishedToday(today);
        assertThat(finished).extracting(DailyPlan.Finished::kind).containsExactly(DailyTaskKind.FLASHCARD_REVIEW,
                DailyTaskKind.DICTATION, DailyTaskKind.QUIZ);
        assertThat(finished).extracting(DailyPlan.Finished::completionPercent).containsExactly(75, 90, 85);

        var stillScheduled = DailyPathServiceImpl
                .roadmapCandidate(new TodayItem("QUIZ", quiz, null, "Tenses", "GRAMMAR", 85, 100)).orElseThrow();
        var nodes = DailyPlan.buildInPlanOrder(finished, List.of(stillScheduled));

        assertThat(nodes).extracting(DailyPlan.Node::targetId).containsExactly(set, lesson, quiz);
        assertThat(nodes).extracting(DailyPlan.Node::status).containsExactly(DailyTaskStatus.COMPLETED,
                DailyTaskStatus.COMPLETED, DailyTaskStatus.CURRENT);
    }
}
