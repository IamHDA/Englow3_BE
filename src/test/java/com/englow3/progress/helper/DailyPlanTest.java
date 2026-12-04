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
    private static final UUID QUIZ = UUID.randomUUID();

    @Test
    void plansNothingForALearnerWithNoWorkAndNoHistory() {
        assertThat(DailyPlan.build(List.of(), List.of())).isEmpty();
    }

    @Test
    void marksOnlyTheFirstOutstandingTaskAsCurrent() {
        List<Node> nodes = DailyPlan.build(List.of(),
                List.of(new Candidate(DailyTaskKind.FLASHCARD_REVIEW, SET, "Core 500", 12, 0, 40),
                        new Candidate(DailyTaskKind.QUIZ, QUIZ, "Tenses", 10, 0, null)));

        assertThat(nodes).extracting(Node::status).containsExactly(DailyTaskStatus.CURRENT, DailyTaskStatus.UPCOMING);
    }

    /** Due cards come before anything else: they are the only work in the product with a schedule behind it. */
    @Test
    void putsScheduledReviewsAheadOfEverythingElse() {
        List<Node> nodes = DailyPlan.build(List.of(),
                List.of(new Candidate(DailyTaskKind.QUIZ, QUIZ, "Tenses", 10, 0, null),
                        new Candidate(DailyTaskKind.DICTATION, LESSON, "Airport", 4, 0, 20),
                        new Candidate(DailyTaskKind.FLASHCARD_REVIEW, SET, "Core 500", 12, 0, 40)));

        assertThat(nodes).extracting(Node::kind).containsExactly(DailyTaskKind.FLASHCARD_REVIEW,
                DailyTaskKind.DICTATION, DailyTaskKind.QUIZ);
    }

    /** The learner's roadmap decided the order; the plan keeps it, and lists a target once even if offered twice. */
    @Test
    void keepsTheRoadmapsOrderAndListsEachTargetOnce() {
        UUID milestone = UUID.randomUUID();
        List<Node> nodes = DailyPlan.buildInPlanOrder(List.of(),
                List.of(new Candidate(DailyTaskKind.FLASHCARD_REVIEW, SET, "Core 500", 12, 0, 40),
                        new Candidate(DailyTaskKind.QUIZ, QUIZ, "Tenses", 1, 0, null),
                        new Candidate(DailyTaskKind.DICTATION, LESSON, "Airport", 1, 0, 20),
                        new Candidate(DailyTaskKind.FLASHCARD_REVIEW, SET, "Core 500", 1, 0, 40),
                        new Candidate(DailyTaskKind.MILESTONE, milestone, "Kiểm tra", 1, 0, null)));

        assertThat(nodes).extracting(Node::kind).containsExactly(DailyTaskKind.FLASHCARD_REVIEW, DailyTaskKind.QUIZ,
                DailyTaskKind.DICTATION, DailyTaskKind.MILESTONE);
        assertThat(nodes.getLast().xpReward()).isEqualTo(ExperiencePoints.EXAM_ATTEMPT_XP);
    }

    @Test
    void listsWorkFinishedTodayAsCompletedBeforeWhatIsLeft() {
        List<Node> nodes = DailyPlan.build(List.of(new Finished(DailyTaskKind.DICTATION, LESSON, "Airport", 6, 88)),
                List.of(new Candidate(DailyTaskKind.QUIZ, QUIZ, "Tenses", 10, 0, null)));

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
                List.of(new Candidate(DailyTaskKind.QUIZ, shared, "Tenses", 10, 0, null)));

        assertThat(nodes).hasSize(2);
    }

    @Test
    void advertisesTheRewardTheWorkActuallyPays() {
        List<Node> nodes = DailyPlan.build(List.of(),
                List.of(new Candidate(DailyTaskKind.FLASHCARD_REVIEW, SET, "Core 500", 12, 0, 40),
                        new Candidate(DailyTaskKind.DICTATION, LESSON, "Airport", 4, 0, 20),
                        new Candidate(DailyTaskKind.QUIZ, QUIZ, "Tenses", 10, 0, null)));

        assertThat(nodes).extracting(Node::xpReward).containsExactly(12L * ExperiencePoints.FLASHCARD_REVIEW_XP,
                4L * ExperiencePoints.DICTATION_SENTENCE_XP, (long) ExperiencePoints.QUIZ_ATTEMPT_XP);
    }

    /** A quiz pays per submission, so a ten-question quiz and a thirty-question quiz are worth the same. */
    @Test
    void paysPerQuizRatherThanPerQuestion() {
        assertThat(DailyPlan.xpFor(DailyTaskKind.QUIZ, 30)).isEqualTo(DailyPlan.xpFor(DailyTaskKind.QUIZ, 10));
    }

    @Test
    void promisesNothingForWorkAlreadyDone() {
        List<Node> nodes = DailyPlan.build(List.of(new Finished(DailyTaskKind.QUIZ, QUIZ, "Tenses", 1, 92)), List.of());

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
    void ordersEveryKindAndPutsTranslationWithTheShortExercises() {
        assertThat(DailyPlan.KIND_ORDER).containsExactlyInAnyOrder(DailyTaskKind.values());

        UUID set = UUID.randomUUID();
        UUID prompt = UUID.randomUUID();
        UUID exam = UUID.randomUUID();
        List<Node> nodes = DailyPlan.build(List.of(),
                List.of(new Candidate(DailyTaskKind.PRONUNCIATION, prompt, "Ship or sheep", 1, 0, null),
                        new Candidate(DailyTaskKind.WRITING, exam, "Mock - Task 1", 1, 0, null, UUID.randomUUID()),
                        new Candidate(DailyTaskKind.TRANSLATION, set, "At the market", 6, 0, null),
                        new Candidate(DailyTaskKind.QUIZ, QUIZ, "Tenses", 10, 0, null)));

        assertThat(nodes).extracting(Node::kind).containsExactly(DailyTaskKind.QUIZ, DailyTaskKind.TRANSLATION,
                DailyTaskKind.WRITING, DailyTaskKind.PRONUNCIATION);
    }

    /** A pronunciation node is one prompt and pays the per-prompt rate; a translation node pays per sentence left. */
    @Test
    void advertisesPronunciationPerPromptAndTranslationPerSentence() {
        UUID set = UUID.randomUUID();
        UUID prompt = UUID.randomUUID();
        List<Node> nodes = DailyPlan.buildInPlanOrder(List.of(),
                List.of(new Candidate(DailyTaskKind.PRONUNCIATION, prompt, "Ship or sheep", 1, 0, null),
                        new Candidate(DailyTaskKind.TRANSLATION, set, "At the market", 6, 0, 25)));

        assertThat(nodes).extracting(Node::xpReward).containsExactly((long) ExperiencePoints.PRONUNCIATION_PROMPT_XP,
                6L * ExperiencePoints.TRANSLATION_SENTENCE_XP);
    }

    /**
     * A prompt pays once a day. One assessed today that the roadmap still schedules (its score is under the target)
     * shows once, as the outstanding node, and promises nothing more until tomorrow.
     */
    @Test
    void aPromptAlreadyAssessedTodayIsListedOnceAndPromisesNothingMore() {
        UUID prompt = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        List<Node> nodes = DailyPlan.buildInPlanOrder(
                List.of(new Finished(DailyTaskKind.PRONUNCIATION, prompt, "Ship or sheep", 1, 55)),
                List.of(new Candidate(DailyTaskKind.PRONUNCIATION, prompt, "Ship or sheep", 1, 0, 55),
                        new Candidate(DailyTaskKind.PRONUNCIATION, other, "Think or sink", 1, 0, null)));

        assertThat(nodes).extracting(Node::targetId).containsExactly(prompt, other);
        assertThat(nodes).extracting(Node::status).containsExactly(DailyTaskStatus.CURRENT, DailyTaskStatus.UPCOMING);
        assertThat(nodes).extracting(Node::xpReward).containsExactly(0L,
                (long) ExperiencePoints.PRONUNCIATION_PROMPT_XP);
    }

    /** Finished translation and pronunciation work is a tick with today's best, and pays nothing more on the node. */
    @Test
    void listsTodaysTranslationAndPronunciationAsCompleted() {
        UUID set = UUID.randomUUID();
        UUID prompt = UUID.randomUUID();
        List<Node> nodes = DailyPlan.build(
                List.of(new Finished(DailyTaskKind.TRANSLATION, set, "At the market", 4, 81),
                        new Finished(DailyTaskKind.PRONUNCIATION, prompt, "Ship or sheep", 1, 72)),
                List.of(new Candidate(DailyTaskKind.QUIZ, QUIZ, "Tenses", 10, 0, null)));

        assertThat(nodes).extracting(Node::status).containsExactly(DailyTaskStatus.COMPLETED, DailyTaskStatus.COMPLETED,
                DailyTaskStatus.CURRENT);
        assertThat(nodes).extracting(Node::completionPercent).containsExactly(81, 72, null);
        assertThat(nodes.get(0).xpReward()).isZero();
        assertThat(nodes.get(1).xpReward()).isZero();
    }
}
