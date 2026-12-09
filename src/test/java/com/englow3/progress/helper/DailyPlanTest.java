package com.englow3.progress.helper;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.progress.entity.DailyTaskKind;
import com.englow3.progress.entity.DailyTaskStatus;
import com.englow3.progress.helper.DailyPlan.Candidate;
import com.englow3.progress.helper.DailyPlan.Finished;
import com.englow3.progress.helper.DailyPlan.Node;

class DailyPlanTest {

    private static final UUID SET = UUID.randomUUID();
    private static final UUID LESSON = UUID.randomUUID();
    private static final UUID EXAM = UUID.randomUUID();
    private static final UUID PART = UUID.randomUUID();

    @Test
    void plansNothingForALearnerWithNoWorkAndNoHistory() {
        assertThat(DailyPlan.build(List.of(), List.of())).isEmpty();
    }

    @Test
    void marksOnlyTheFirstOutstandingTaskAsCurrent() {
        List<Node> nodes = DailyPlan.build(List.of(),
                List.of(new Candidate(DailyTaskKind.FLASHCARD_REVIEW, SET, "Core 500", 12, 0, 40),
                        new Candidate(DailyTaskKind.WRITING, EXAM, "Mock - Task 2", 1, 0, null, PART)));

        assertThat(nodes).extracting(Node::status).containsExactly(DailyTaskStatus.CURRENT, DailyTaskStatus.UPCOMING);
    }

    /** Due cards come before anything else: they are the only work in the product with a schedule behind it. */
    @Test
    void putsScheduledReviewsAheadOfEverythingElse() {
        List<Node> nodes = DailyPlan.build(List.of(),
                List.of(new Candidate(DailyTaskKind.WRITING, EXAM, "Mock - Task 2", 1, 0, null, PART),
                        new Candidate(DailyTaskKind.DICTATION, LESSON, "Airport", 4, 0, 20),
                        new Candidate(DailyTaskKind.FLASHCARD_REVIEW, SET, "Core 500", 12, 0, 40)));

        assertThat(nodes).extracting(Node::kind).containsExactly(DailyTaskKind.FLASHCARD_REVIEW,
                DailyTaskKind.DICTATION, DailyTaskKind.WRITING);
    }

    /** The learner's roadmap decided the order; the plan keeps it, and lists a target once even if offered twice. */
    @Test
    void keepsTheRoadmapsOrderAndListsEachTargetOnce() {
        UUID milestone = UUID.randomUUID();
        List<Node> nodes = DailyPlan.buildInPlanOrder(List.of(),
                List.of(new Candidate(DailyTaskKind.FLASHCARD_REVIEW, SET, "Core 500", 12, 0, 40),
                        new Candidate(DailyTaskKind.WRITING, EXAM, "Mock - Task 2", 1, 0, null, PART),
                        new Candidate(DailyTaskKind.DICTATION, LESSON, "Airport", 1, 0, 20),
                        new Candidate(DailyTaskKind.FLASHCARD_REVIEW, SET, "Core 500", 1, 0, 40),
                        new Candidate(DailyTaskKind.MILESTONE, milestone, "Kiểm tra", 1, 0, null)));

        assertThat(nodes).extracting(Node::kind).containsExactly(DailyTaskKind.FLASHCARD_REVIEW, DailyTaskKind.WRITING,
                DailyTaskKind.DICTATION, DailyTaskKind.MILESTONE);
        assertThat(nodes.getLast().xpReward()).isEqualTo(ExperiencePoints.EXAM_ATTEMPT_XP);
    }

    @Test
    void listsWorkFinishedTodayAsCompletedBeforeWhatIsLeft() {
        List<Node> nodes = DailyPlan.build(List.of(new Finished(DailyTaskKind.DICTATION, LESSON, "Airport", 6, 88)),
                List.of(new Candidate(DailyTaskKind.WRITING, EXAM, "Mock - Task 2", 1, 0, null, PART)));

        assertThat(nodes).extracting(Node::status).containsExactly(DailyTaskStatus.COMPLETED, DailyTaskStatus.CURRENT);
        assertThat(nodes).extracting(Node::order).containsExactly(1, 2);
    }

    /**
     * The case that decides whether the roadmap contradicts itself. A set worked on this morning that still has cards
     * due must appear once, as work to finish - not as a tick and a to-do for the same set.
     */
    @Test
    void showsAPartlyFinishedSetOnceAsOutstanding() {
        List<Node> nodes = DailyPlan.build(
                List.of(new Finished(DailyTaskKind.FLASHCARD_REVIEW, SET, "Core 500", 5, 70)),
                List.of(new Candidate(DailyTaskKind.FLASHCARD_REVIEW, SET, "Core 500", 12, 5, 40)));

        assertThat(nodes).singleElement().satisfies(node -> {
            assertThat(node.status()).isEqualTo(DailyTaskStatus.CURRENT);
            assertThat(node.unitsRemaining()).isEqualTo(12);
            assertThat(node.unitsDoneToday()).isEqualTo(5);
        });
    }

    /** Same target id, different kind, is a different thing. Nothing should collapse them. */
    @Test
    void doesNotConfuseTwoKindsThatShareAnId() {
        UUID shared = UUID.randomUUID();

        List<Node> nodes = DailyPlan.build(List.of(new Finished(DailyTaskKind.DICTATION, shared, "Airport", 6, 88)),
                List.of(new Candidate(DailyTaskKind.FLASHCARD_REVIEW, shared, "Core 500", 12, 0, null)));

        assertThat(nodes).hasSize(2);
    }

    @Test
    void advertisesTheRewardTheWorkActuallyPays() {
        List<Node> nodes = DailyPlan.build(List.of(),
                List.of(new Candidate(DailyTaskKind.FLASHCARD_REVIEW, SET, "Core 500", 12, 0, 40),
                        new Candidate(DailyTaskKind.DICTATION, LESSON, "Airport", 4, 0, 20),
                        new Candidate(DailyTaskKind.WRITING, EXAM, "Mock - Task 2", 1, 0, null, PART)));

        assertThat(nodes).extracting(Node::xpReward).containsExactly(12L * ExperiencePoints.FLASHCARD_REVIEW_XP,
                4L * ExperiencePoints.DICTATION_SENTENCE_XP, (long) ExperiencePoints.PRODUCTIVE_ATTEMPT_XP);
    }

    /** A Writing/Speaking part pays per hand-in, however many questions the part holds. */
    @Test
    void paysPerPartRatherThanPerQuestion() {
        assertThat(DailyPlan.xpFor(DailyTaskKind.WRITING, 3)).isEqualTo(DailyPlan.xpFor(DailyTaskKind.WRITING, 1));
    }

    @Test
    void promisesNothingForWorkAlreadyDone() {
        List<Node> nodes = DailyPlan.build(List.of(new Finished(DailyTaskKind.DICTATION, LESSON, "Airport", 6, 92)),
                List.of());

        assertThat(nodes).singleElement().satisfies(node -> {
            assertThat(node.xpReward()).isZero();
            assertThat(node.unitsRemaining()).isZero();
            assertThat(node.completionPercent()).isEqualTo(92);
        });
    }

    /** Two parts of one paper share the exam id; neither hides, drops or finishes the other. */
    @Test
    void tellsTwoPartsOfTheSameExamApart() {
        UUID exam = UUID.randomUUID();
        UUID task1 = UUID.randomUUID();
        UUID task2 = UUID.randomUUID();
        var done = new Finished(DailyTaskKind.WRITING, exam, "Mock - Task 1", 1, null, task1);
        var next = new Candidate(DailyTaskKind.WRITING, exam, "Mock - Task 2", 1, 0, null, task2);

        List<Node> nodes = DailyPlan.build(List.of(done), List.of(next, next));
        List<Node> inPlanOrder = DailyPlan.buildInPlanOrder(List.of(done), List.of(next, next));

        assertThat(nodes).extracting(Node::partId).containsExactly(task1, task2, task2);
        assertThat(inPlanOrder).extracting(Node::status).containsExactly(DailyTaskStatus.COMPLETED,
                DailyTaskStatus.CURRENT);
        assertThat(inPlanOrder).extracting(Node::targetId).containsOnly(exam);
    }

    /** Every kind has a place in the order, so none falls to the front by being unknown to the list. */
    @Test
    void ordersEveryKindAndPutsTheShortExercisesAheadOfTheLongParts() {
        assertThat(DailyPlan.KIND_ORDER).containsExactlyInAnyOrder(DailyTaskKind.values());

        UUID exam = UUID.randomUUID();
        UUID set = UUID.randomUUID();
        List<Node> nodes = DailyPlan.build(List.of(),
                List.of(new Candidate(DailyTaskKind.SPEAKING, exam, "Mock - Part 2", 1, 0, null, UUID.randomUUID()),
                        new Candidate(DailyTaskKind.WRITING, exam, "Mock - Task 1", 1, 0, null, UUID.randomUUID()),
                        new Candidate(DailyTaskKind.DICTATION, LESSON, "Airport", 4, 0, null),
                        new Candidate(DailyTaskKind.FLASHCARD_REVIEW, set, "Travel", 12, 0, null)));

        assertThat(nodes).extracting(Node::kind).containsExactly(DailyTaskKind.FLASHCARD_REVIEW,
                DailyTaskKind.DICTATION, DailyTaskKind.WRITING, DailyTaskKind.SPEAKING);
    }

    /** A card or a sentence pays per unit left; a Writing/Speaking part and a milestone pay once. */
    @Test
    void advertisesWhatFinishingEachKindOfNodePays() {
        assertThat(DailyPlan.xpFor(DailyTaskKind.FLASHCARD_REVIEW, 12))
                .isEqualTo(12L * ExperiencePoints.FLASHCARD_REVIEW_XP);
        assertThat(DailyPlan.xpFor(DailyTaskKind.DICTATION, 6)).isEqualTo(6L * ExperiencePoints.DICTATION_SENTENCE_XP);
        assertThat(DailyPlan.xpFor(DailyTaskKind.WRITING, 1)).isEqualTo(ExperiencePoints.PRODUCTIVE_ATTEMPT_XP);
        assertThat(DailyPlan.xpFor(DailyTaskKind.MILESTONE, 1)).isEqualTo(ExperiencePoints.EXAM_ATTEMPT_XP);
    }
}
