package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;

/**
 * The attempt sweep against real tables: the transaction, the attempt's row lock and what is written for a section the
 * server hands in. Rows are written as SQL so the entities' own mappings are what gets checked.
 */
class ExamAttemptSweepIntegrationTest extends PostgresIntegrationTest {

    @Autowired
    private ExamAttemptSectionService sections;

    @Autowired
    private JdbcClient jdbc;

    private UUID learner;
    private UUID exam;

    /** A paper with one Writing section holding one essay question; the attempt started two days into a week. */
    private UUID essayQuestion() {
        learner = new LearnerFixture(jdbc).learner();
        ExamFixture fixture = new ExamFixture(jdbc);
        exam = fixture.publishedExam("Sweep " + UUID.randomUUID(), learner);
        UUID set = fixture.questionSet(fixture.part(fixture.section(exam, 1, "WRITING"), 1, "Task 2"), 1);
        UUID question = UUID.randomUUID();
        jdbc.sql("""
                insert into questions (id, question_set_id, question_type, content, difficulty_level, skill_type,
                                       order_no, max_raw_score, explanation, rubric_notes, minimum_words, task_type)
                values (:id, :set, 'WRITTEN_RESPONSE', 'Discuss both views', 'MEDIUM', 'WRITING', 1, 10, 'None',
                        'Band 7 needs a position', 250, 'TASK_2')
                """).param("id", question).param("set", set).update();
        return question;
    }

    private UUID attempt(String startedAgo, String deadlineIn) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into exam_attempts (id, exam_id, exam_version_number, user_id, status, started_at, expires_at,
                                           deadline_at, max_raw_score, question_count, mode)
                values (:id, :exam, 1, :user, 'IN_PROGRESS', now() - cast(:started as interval),
                        now() + cast(:deadline as interval), now() + cast(:deadline as interval), 10, 1, 'FULL')
                """).param("id", id).param("exam", exam).param("user", learner).param("started", startedAgo)
                .param("deadline", deadlineIn).update();
        return id;
    }

    private void openWritingSection(UUID attempt, String startedAgo, String expiresIn) {
        jdbc.sql("""
                insert into attempt_section_results (id, exam_attempt_id, section_type, max_raw_score, question_count,
                                                     status, started_at, expires_at, submitted_at)
                values (:id, :attempt, 'WRITING', 10, 1, 'IN_PROGRESS', now() - cast(:started as interval),
                        now() + cast(:expires as interval), null)
                """).param("id", UUID.randomUUID()).param("attempt", attempt).param("started", startedAgo)
                .param("expires", expiresIn).update();
    }

    private void waitingWritingSection(UUID attempt) {
        jdbc.sql("""
                insert into attempt_section_results (id, exam_attempt_id, section_type, max_raw_score, question_count,
                                                     status, submitted_at)
                values (:id, :attempt, 'WRITING', 10, 1, 'NOT_STARTED', null)
                """).param("id", UUID.randomUUID()).param("attempt", attempt).update();
    }

    private String one(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(String.class).single();
    }

    private long count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Long.class).single();
    }

    @Test
    void handsInTheLastDraftOfASectionWhoseClockRanOutAndSendsItToGradingOnce() {
        UUID question = essayQuestion();
        UUID attempt = attempt("2 days", "5 days");
        openWritingSection(attempt, "3 hours", "-2 hours");
        jdbc.sql("""
                insert into exam_attempt_drafts (attempt_id, answers, revision, saved_at)
                values (:attempt, cast(:answers as jsonb), 4, now() - interval '150 minutes')
                """).param("attempt", attempt)
                .param("answers",
                        "[{\"questionId\":\"%s\",\"selectedOptionIds\":[],\"textAnswer\":\"What I had typed\"}]"
                                .formatted(question))
                .update();

        sections.sweep(attempt);

        assertThat(one("select status from attempt_section_results where exam_attempt_id = :id", attempt))
                .isEqualTo("SUBMITTED");
        assertThat(count("""
                select count(*) from attempt_section_results
                 where exam_attempt_id = :id and submitted_at = expires_at
                """, attempt)).isEqualTo(1);
        assertThat(one("select text_answer from attempt_answers where exam_attempt_id = :id", attempt))
                .isEqualTo("What I had typed");
        assertThat(one("select grading_status from attempt_answers where exam_attempt_id = :id", attempt))
                .isEqualTo("AWAITING_MARKS");
        assertThat(
                count("""
                        select count(*) from attempt_answers a join attempt_section_results s on s.exam_attempt_id = a.exam_attempt_id
                         where a.exam_attempt_id = :id and a.answered_at = s.expires_at
                        """,
                        attempt)).isEqualTo(1);
        assertThat(count("""
                select count(*) from answer_gradings g join attempt_answers a on a.id = g.answer_id
                 where a.exam_attempt_id = :id
                """, attempt)).isEqualTo(1);
        assertThat(one("select status from exam_attempts where id = :id", attempt)).isEqualTo("AWAITING_GRADES");

        sections.sweep(attempt);

        assertThat(count("select count(*) from attempt_answers where exam_attempt_id = :id", attempt)).isEqualTo(1);
        assertThat(count("""
                select count(*) from answer_gradings g join attempt_answers a on a.id = g.answer_id
                 where a.exam_attempt_id = :id
                """, attempt)).isEqualTo(1);
        assertThat(one("select status from exam_attempts where id = :id", attempt)).isEqualTo("AWAITING_GRADES");
    }

    @Test
    void handsInNothingForASectionWithoutADraftAndScoresItAtOnce() {
        essayQuestion();
        UUID attempt = attempt("2 days", "5 days");
        openWritingSection(attempt, "3 hours", "-2 hours");

        sections.sweep(attempt);

        assertThat(one("select status from attempt_section_results where exam_attempt_id = :id", attempt))
                .isEqualTo("SUBMITTED");
        assertThat(one("select grading_status from attempt_answers where exam_attempt_id = :id", attempt))
                .isEqualTo("GRADED");
        assertThat(one("select status from exam_attempts where id = :id", attempt)).isEqualTo("SCORED");
    }

    /** Scoring is announced inside the sweep's transaction: a placement paper sets the learner's level with it. */
    @Test
    void recordsThePlacementLevelWhenTheSweepScoresAPlacementPaper() {
        essayQuestion();
        jdbc.sql("update exams set exam_type = 'PLACEMENT' where id = :id").param("id", exam).update();
        UUID attempt = attempt("2 days", "5 days");
        openWritingSection(attempt, "3 hours", "-2 hours");

        sections.sweep(attempt);

        assertThat(one("select status from exam_attempts where id = :id", attempt)).isEqualTo("SCORED");
        assertThat(jdbc.sql("select placement_attempt_id from learner_profiles where user_id = :id")
                .param("id", learner).query(UUID.class).single()).isEqualTo(attempt);
    }

    @Test
    void recordsNoPlacementLevelWhenTheSweepScoresAnotherKindOfPaper() {
        essayQuestion();
        UUID attempt = attempt("2 days", "5 days");
        openWritingSection(attempt, "3 hours", "-2 hours");

        sections.sweep(attempt);

        assertThat(one("select status from exam_attempts where id = :id", attempt)).isEqualTo("SCORED");
        assertThat(count("select count(*) from learner_profiles where user_id = :id", learner)).isZero();
    }

    @Test
    void expiresAnAttemptPastItsDeadlineWithASectionNeverOpened() {
        essayQuestion();
        UUID attempt = attempt("10 days", "-3 days");
        waitingWritingSection(attempt);

        sections.sweep(attempt);
        sections.sweep(attempt);

        assertThat(one("select status from exam_attempts where id = :id", attempt)).isEqualTo("EXPIRED");
        assertThat(one("select status from attempt_section_results where exam_attempt_id = :id", attempt))
                .isEqualTo("NOT_STARTED");
    }

    @Test
    void leavesASectionStillOnItsClockOpen() {
        essayQuestion();
        UUID attempt = attempt("2 days", "5 days");
        openWritingSection(attempt, "1 minute", "1 hour");

        sections.sweep(attempt);

        assertThat(one("select status from attempt_section_results where exam_attempt_id = :id", attempt))
                .isEqualTo("IN_PROGRESS");
        assertThat(one("select status from exam_attempts where id = :id", attempt)).isEqualTo("IN_PROGRESS");
    }
}
