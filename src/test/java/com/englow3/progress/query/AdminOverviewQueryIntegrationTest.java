package com.englow3.progress.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;

/**
 * The administrator's overview, counted against a real database.
 * <p>
 * The container is shared with every other integration test, so each test compares before and after rather than
 * asserting totals it cannot control.
 */
class AdminOverviewQueryIntegrationTest extends PostgresIntegrationTest {

    private static final Instant WEEK_AGO = Instant.now().minus(7, ChronoUnit.DAYS);

    @Autowired
    private AdminOverviewQuery query;

    @Autowired
    private JdbcClient jdbc;

    private AdminOverviewQuery.ContentCounts flashcards() {
        return query.contentCounts().stream().filter(row -> row.kind().equals("FLASHCARD_SET")).findFirst()
                .orElseThrow();
    }

    @Test
    void listsEveryKindOfContent() {
        assertThat(query.contentCounts()).extracting(AdminOverviewQuery.ContentCounts::kind).containsExactly(
                "FLASHCARD_SET", "DICTATION_LESSON", "EXAM", "WRITING_ASSESSMENT", "SPEAKING_ASSESSMENT");
    }

    /** Writing and Speaking prompts are the productive questions inside exam papers, counted by the paper's status. */
    @Test
    void countsWritingAndSpeakingQuestionsOfExamsByPaperStatus() {
        var before = counts("WRITING_ASSESSMENT");
        var speakingBefore = counts("SPEAKING_ASSESSMENT");
        UUID author = new LearnerFixture(jdbc).learner();
        ExamFixture exams = new ExamFixture(jdbc);
        UUID published = exams.publishedExam("Live paper", author);
        UUID draft = exams.publishedExam("Draft paper", author);
        jdbc.sql("update exams set status = 'DRAFT' where id = :id").param("id", draft).update();
        for (UUID exam : new UUID[] { published, draft }) {
            UUID part = exams.part(exams.section(exam, 1, "WRITING"), 1, "Task 1");
            UUID set = exams.questionSet(part, 1);
            for (int order = 1; order <= 2; order++) {
                productiveQuestion(set, order, "WRITTEN_RESPONSE", "WRITING");
            }
        }
        productiveQuestion(exams.questionSet(exams.part(exams.section(published, 2, "SPEAKING"), 1, "Part 1"), 1), 1,
                "SPOKEN_RESPONSE", "SPEAKING");

        var after = counts("WRITING_ASSESSMENT");
        assertThat(after.published() - before.published()).isEqualTo(2);
        assertThat(after.drafts() - before.drafts()).isEqualTo(2);
        var speakingAfter = counts("SPEAKING_ASSESSMENT");
        assertThat(speakingAfter.published() - speakingBefore.published()).isEqualTo(1);
        assertThat(speakingAfter.drafts()).isEqualTo(speakingBefore.drafts());
    }

    private AdminOverviewQuery.ContentCounts counts(String kind) {
        return query.contentCounts().stream().filter(row -> row.kind().equals(kind)).findFirst().orElseThrow();
    }

    private void productiveQuestion(UUID set, int order, String type, String skill) {
        jdbc.sql("""
                insert into questions (id, question_set_id, question_type, content, difficulty_level, skill_type,
                                       order_no, max_raw_score)
                values (:id, :set, :type, 'Prompt', 'MEDIUM', :skill, :order, 9)
                """).param("id", UUID.randomUUID()).param("set", set).param("type", type).param("skill", skill)
                .param("order", order).update();
    }

    @Test
    void countsDraftsAndPublishedSetsApart() {
        var before = flashcards();
        LearnerFixture fixture = new LearnerFixture(jdbc);
        UUID author = fixture.learner();

        fixture.draftFlashcardSet("Draft one", author);
        fixture.publishedFlashcardSet("Live one", author);

        var after = flashcards();
        assertThat(after.drafts() - before.drafts()).isEqualTo(1);
        assertThat(after.published() - before.published()).isEqualTo(1);
        assertThat(after.pendingReview()).isEqualTo(before.pendingReview());
    }

    /** A learner who did three things this week is one active learner, not three. */
    @Test
    void countsAnActiveLearnerOnce() {
        var before = query.activitySince(WEEK_AGO);
        LearnerFixture fixture = new LearnerFixture(jdbc);
        UUID learner = fixture.learner();
        UUID set = fixture.publishedFlashcardSet("Core", learner);
        UUID card = fixture.flashcard(set, 1, "agenda");
        UUID lesson = fixture.publishedDictationLesson("Airport", learner);
        UUID sentence = fixture.dictationSentence(lesson, 1, "The gate is closed.");

        fixture.reviewLog(learner, card, set, "GOOD", Instant.now());
        fixture.reviewLog(learner, card, set, "AGAIN", Instant.now());
        fixture.dictationAttempt(learner, lesson, sentence, "The gate is closed.", new BigDecimal("100"),
                Instant.now());

        var after = query.activitySince(WEEK_AGO);
        assertThat(after.activeLearners() - before.activeLearners()).isEqualTo(1);
        assertThat(after.cardReviews() - before.cardReviews()).isEqualTo(2);
        assertThat(after.dictationSentences() - before.dictationSentences()).isEqualTo(1);
        assertThat(after.learners() - before.learners()).isEqualTo(1);
    }

    @Test
    void leavesOutActivityBeforeThePeriod() {
        var before = query.activitySince(WEEK_AGO);
        LearnerFixture fixture = new LearnerFixture(jdbc);
        UUID learner = fixture.learner();
        UUID set = fixture.publishedFlashcardSet("Core", learner);
        UUID card = fixture.flashcard(set, 1, "brief");

        fixture.reviewLog(learner, card, set, "GOOD", WEEK_AGO.minus(3, ChronoUnit.DAYS));

        var after = query.activitySince(WEEK_AGO);
        assertThat(after.cardReviews()).isEqualTo(before.cardReviews());
        assertThat(after.activeLearners()).isEqualTo(before.activeLearners());
    }
}
