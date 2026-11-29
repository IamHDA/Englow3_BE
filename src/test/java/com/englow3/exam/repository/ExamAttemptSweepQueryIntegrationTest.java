package com.englow3.exam.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;

/** The two queries the attempt sweep reads its work from, against real tables. */
class ExamAttemptSweepQueryIntegrationTest extends PostgresIntegrationTest {

    private static final PageRequest EVERYTHING = PageRequest.of(0, 1000);

    @Autowired
    private ExamAttemptRepository attempts;

    @Autowired
    private JdbcClient jdbc;

    private UUID exam() {
        UUID author = new LearnerFixture(jdbc).learner();
        return new ExamFixture(jdbc).publishedExam("Sweep " + UUID.randomUUID(), author);
    }

    /** An attempt that started ten days ago with a deadline the given number of days after that. */
    private UUID attempt(String status, Integer deadlineDaysAfterStart) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into exam_attempts (id, exam_id, exam_version_number, user_id, status, started_at, expires_at,
                                           deadline_at, max_raw_score, question_count, mode)
                values (:id, :exam, 1, :user, :status, now() - interval '10 days',
                        now() - interval '10 days' + make_interval(days => coalesce(:days, 0)) + interval '1 hour',
                        case when :days is null then null
                             else now() - interval '10 days' + make_interval(days => :days) end,
                        100, 10, 'FULL')
                """).param("id", id).param("exam", exam()).param("user", new LearnerFixture(jdbc).learner())
                .param("status", status).param("days", deadlineDaysAfterStart, java.sql.Types.INTEGER).update();
        return id;
    }

    private void section(UUID attempt, String type, String status, String startedAgo, String expiresIn) {
        jdbc.sql("""
                insert into attempt_section_results (id, exam_attempt_id, section_type, max_raw_score, question_count,
                                                     status, started_at, expires_at, submitted_at)
                values (:id, :attempt, :type, 10, 5, :status,
                        now() - cast(:started as interval), now() + cast(:expires as interval), null)
                """).param("id", UUID.randomUUID()).param("attempt", attempt).param("type", type)
                .param("status", status).param("started", startedAgo).param("expires", expiresIn).update();
    }

    @Test
    void anOpenAttemptPastItsDeadlineIsDue() {
        UUID pastDeadline = attempt("IN_PROGRESS", 7);
        UUID beforeDeadline = attempt("IN_PROGRESS", 30);

        var due = attempts.findIdsDueForSweep(Instant.now(), EVERYTHING);

        assertThat(due).contains(pastDeadline).doesNotContain(beforeDeadline);
    }

    @Test
    void anOpenAttemptWithASectionPastItsOwnClockIsDueEvenBeforeTheDeadline() {
        UUID overdue = attempt("IN_PROGRESS", 30);
        section(overdue, "LISTENING", "IN_PROGRESS", "2 hours", "-1 hour");
        UUID onItsClock = attempt("IN_PROGRESS", 30);
        section(onItsClock, "LISTENING", "IN_PROGRESS", "1 minute", "1 hour");
        UUID handedIn = attempt("IN_PROGRESS", 30);
        jdbc.sql("""
                insert into attempt_section_results (id, exam_attempt_id, section_type, max_raw_score, question_count,
                                                     status, submitted_at)
                values (:id, :attempt, 'LISTENING', 10, 5, 'SUBMITTED', now() - interval '3 days')
                """).param("id", UUID.randomUUID()).param("attempt", handedIn).update();

        var due = attempts.findIdsDueForSweep(Instant.now(), EVERYTHING);

        assertThat(due).contains(overdue).doesNotContain(onItsClock, handedIn);
    }

    @Test
    void aSingleSittingAndAnAttemptAlreadyDecidedAreNeverDue() {
        UUID singleSitting = attempt("IN_PROGRESS", null);
        UUID expired = attempt("EXPIRED", 7);
        UUID scored = attempt("SCORED", 7);
        UUID waiting = attempt("AWAITING_GRADES", 7);

        var due = attempts.findIdsDueForSweep(Instant.now(), EVERYTHING);

        assertThat(due).doesNotContain(singleSitting, expired, scored, waiting);
    }

    @Test
    void theOldestDeadlineIsSweptFirst() {
        UUID later = attempt("IN_PROGRESS", 8);
        UUID earlier = attempt("IN_PROGRESS", 3);

        var due = attempts.findIdsDueForSweep(Instant.now(), EVERYTHING);

        assertThat(due).containsSubsequence(earlier, later);
    }

    @Test
    void anAttemptWaitingOnMarksIsListedAndNoOtherIs() {
        UUID waiting = attempt("AWAITING_GRADES", 9);
        UUID open = attempt("IN_PROGRESS", 7);
        UUID scored = attempt("SCORED", 7);
        UUID expired = attempt("EXPIRED", 7);

        var listed = attempts.findIdsAwaitingGrades(EVERYTHING);

        assertThat(listed).contains(waiting).doesNotContain(open, scored, expired);
    }

    @Test
    void waitingAttemptsAreListedOldestDeadlineFirst() {
        UUID later = attempt("AWAITING_GRADES", 9);
        UUID earlier = attempt("AWAITING_GRADES", 4);

        assertThat(attempts.findIdsAwaitingGrades(EVERYTHING)).containsSubsequence(earlier, later);
    }
}
