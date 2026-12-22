package com.englow3.grading.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.grading.entity.AnswerGradingStatus;
import com.englow3.grading.entity.GradingSkill;
import com.englow3.grading.query.GradingReviewQuery.Row;
import com.englow3.shared.persistence.SqlTime;
import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;

/**
 * The suite shares one database, so every assertion is about a reviewer created for the test: what they may see cannot
 * include another test's rows. The administrator case is the exception and sorts its own rows first by their age.
 */
class GradingReviewQueryIntegrationTest extends PostgresIntegrationTest {
    // Dated far ahead: the queue lists the newest first, so these rows lead the page whatever else the suite left
    // behind.
    private static final Instant BASE = Instant.parse("2100-01-01T00:00:00Z");
    private static final String REPORT = """
            {"criteria":[{"key":"TASK_RESPONSE","score":6,"feedback":"a"},{"key":"COHERENCE_COHESION","score":6,"feedback":"b"},
            {"key":"LEXICAL_RESOURCE","score":6,"feedback":"c"},{"key":"GRAMMATICAL_RANGE","score":6,"feedback":"d"}]}
            """;

    @Autowired
    private GradingReviewQuery query;

    @Autowired
    private JdbcClient jdbc;

    private UUID learner;
    private UUID me;
    private UUID other;
    private UUID examId;
    private UUID sectionId;
    private UUID setId;
    private UUID questionId;

    @BeforeEach
    void setUp() {
        LearnerFixture fixture = new LearnerFixture(jdbc);
        learner = fixture.learner();
        me = fixture.staff("Me");
        other = fixture.staff("Other");
        ExamFixture papers = new ExamFixture(jdbc);
        examId = papers.publishedExam("Grading review " + learner, other);
        sectionId = papers.section(examId, 1, "WRITING");
        setId = papers.questionSet(papers.part(sectionId, 1, "Task 2"), 1);
        questionId = papers.responseQuestion(setId, 1, "WRITTEN_RESPONSE", "TASK_2");
    }

    /**
     * Deleting the answers takes their gradings and assignments with them; the paper and the users go after, so a rerun
     * starts clean.
     */
    @AfterEach
    void removeRows() {
        jdbc.sql("delete from ai_jobs where idempotency_key like 'backfill-test:%'").update();
        jdbc.sql(
                "delete from attempt_answers where exam_attempt_id in (select id from exam_attempts where exam_id = :e)")
                .param("e", examId).update();
        jdbc.sql("delete from exam_attempts where exam_id = :e").param("e", examId).update();
        jdbc.sql("delete from questions where id = :q").param("q", questionId).update();
        jdbc.sql("delete from question_sets where id = :s").param("s", setId).update();
        jdbc.sql("delete from section_parts where exam_section_id = :s").param("s", sectionId).update();
        jdbc.sql("delete from exam_sections where id = :s").param("s", sectionId).update();
        jdbc.sql("delete from exams where id = :e").param("e", examId).update();
        jdbc.sql("delete from users where id in (:ids)").param("ids", java.util.List.of(learner, me, other)).update();
    }

    /** A grading's answer_id references attempt_answers, so each grading needs a real answer: one per attempt. */
    private UUID answer(UUID learnerId) {
        UUID attempt = UUID.randomUUID();
        jdbc.sql("""
                insert into exam_attempts (id, exam_id, user_id, status, started_at, expires_at,
                                           max_raw_score, question_count, score_percentage, mode)
                values (:id, :exam, :user, 'AWAITING_GRADES', now(), now() + interval '1 hour', 10, 1, 0, 'FULL')
                """).param("id", attempt).param("exam", examId).param("user", learnerId).update();
        UUID answer = UUID.randomUUID();
        jdbc.sql("""
                insert into attempt_answers (id, exam_attempt_id, question_id, text_answer, grading_status, answered_at)
                values (:id, :attempt, :question, 'essay', 'AWAITING_GRADE', now())
                """).param("id", answer).param("attempt", attempt).param("question", questionId).update();
        return answer;
    }

    private UUID grading(UUID answer, int revision, String status, UUID submittedBy, UUID author, Instant createdAt) {
        UUID id = UUID.randomUUID();
        boolean completed = status.equals("COMPLETED");
        jdbc.sql(
                """
                        insert into answer_gradings (id, answer_id, revision, submitted_by, prompt_author_id, skill,
                            prompt_snapshot, answer_text, status, overall, report, created_at, graded_at)
                        values (:id, :answer, :revision, :submittedBy, :author, 'WRITING', cast('{}' as jsonb), 'essay', :status,
                            :overall, cast(:report as jsonb), :createdAt, :gradedAt)
                        """)
                .param("id", id).param("answer", answer).param("revision", revision).param("submittedBy", submittedBy)
                .param("author", author).param("status", status)
                .param("overall", completed ? new java.math.BigDecimal("6.0") : null)
                .param("report", completed ? REPORT : null).param("createdAt", SqlTime.at(createdAt))
                .param("gradedAt", completed ? SqlTime.at(createdAt) : null).update();
        return id;
    }

    private UUID waiting(UUID author, Instant createdAt) {
        return grading(answer(learner), 1, "NEEDS_REVIEW", learner, author, createdAt);
    }

    private void completedBy(UUID grading, UUID reviewer) {
        jdbc.sql("update answer_gradings set reviewer_id = :reviewer, note = 'ok' where id = :id")
                .param("reviewer", reviewer).param("id", grading).update();
    }

    private void assign(UUID grading, UUID reviewer, boolean active) {
        jdbc.sql(
                """
                        insert into answer_review_assignments (id, grading_id, reviewer_id, assigned_by, note, created_at, ended_at)
                        values (:id, :grading, :reviewer, :reviewer, 'note', :at, :endedAt)
                        """)
                .param("id", UUID.randomUUID()).param("grading", grading).param("reviewer", reviewer)
                .param("at", SqlTime.at(BASE)).param("endedAt", active ? null : SqlTime.at(BASE.plusSeconds(1)))
                .update();
    }

    private Page<Row> mine(AnswerGradingStatus status) {
        return query.page(me, false, status, null, 0, 100);
    }

    private Row row(Page<Row> page, UUID id) {
        return page.getContent().stream().filter(row -> row.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void aCorrectedAnswerShowsOnlyItsLatestRevision() {
        UUID answer = answer(learner);
        UUID older = grading(answer, 1, "COMPLETED", learner, other, BASE);
        completedBy(older, me);
        UUID latest = grading(answer, 2, "COMPLETED", learner, other, BASE.plusSeconds(60));
        completedBy(latest, me);

        assertThat(mine(AnswerGradingStatus.COMPLETED).getContent()).extracting(Row::id).contains(latest)
                .doesNotContain(older);
    }

    @Test
    void aCorrectionOfAWaitingRowCannotLeaveTheOlderOneInTheQueue() {
        UUID answer = answer(learner);
        UUID older = grading(answer, 1, "COMPLETED", learner, me, BASE);
        UUID latest = grading(answer, 2, "NEEDS_REVIEW", learner, me, BASE.plusSeconds(60));

        assertThat(mine(AnswerGradingStatus.COMPLETED).getContent()).extracting(Row::id).doesNotContain(older);
        assertThat(mine(AnswerGradingStatus.NEEDS_REVIEW).getContent()).extracting(Row::id).contains(latest);
    }

    @Test
    void staffSeeEveryWaitingGradingWhoeverWroteThePrompt() {
        UUID wroteIt = waiting(me, BASE);
        UUID anotherAuthor = waiting(other, BASE);
        UUID noAuthor = waiting(null, BASE);

        assertThat(mine(AnswerGradingStatus.NEEDS_REVIEW).getContent()).extracting(Row::id).contains(wroteIt,
                anotherAuthor, noAuthor);
    }

    @Test
    void staffSeeTheGradingTheyHoldWhoeverWroteThePrompt() {
        UUID held = waiting(other, BASE);
        assign(held, me, true);

        assertThat(row(mine(AnswerGradingStatus.NEEDS_REVIEW), held).assignedTo()).isEqualTo(me);
    }

    @Test
    void aGradingHeldBySomeoneElseStillShowsWhoHoldsIt() {
        UUID moved = waiting(me, BASE);
        assign(moved, other, true);

        assertThat(row(mine(AnswerGradingStatus.NEEDS_REVIEW), moved).assignedTo()).isEqualTo(other);
    }

    @Test
    void anEndedAssignmentDoesNotHoldTheGrading() {
        UUID back = waiting(me, BASE);
        assign(back, other, false);
        UUID stillNotMine = waiting(other, BASE);
        assign(stillNotMine, me, false);

        Page<Row> page = mine(AnswerGradingStatus.NEEDS_REVIEW);

        assertThat(row(page, back).assignedTo()).isNull();
        assertThat(row(page, stillNotMine).assignedTo()).isNull();
    }

    @Test
    void theQueueNarrowsToWritingOrSpeakingAndCountsOnlyThatSkill() {
        UUID written = waiting(me, BASE.plusSeconds(1));
        UUID spoken = waiting(me, BASE.plusSeconds(2));
        jdbc.sql("""
                update answer_gradings set skill = 'SPEAKING', answer_text = null, audio_object_key = 'speaking/a.webm'
                where id = :id
                """).param("id", spoken).update();

        Page<Row> writing = query.page(me, false, AnswerGradingStatus.NEEDS_REVIEW, GradingSkill.WRITING, 0, 100);
        Page<Row> speaking = query.page(me, false, AnswerGradingStatus.NEEDS_REVIEW, GradingSkill.SPEAKING, 0, 100);
        Page<Row> both = query.page(me, false, AnswerGradingStatus.NEEDS_REVIEW, null, 0, 100);

        assertThat(writing.getContent()).extracting(Row::id).contains(written).doesNotContain(spoken);
        assertThat(speaking.getContent()).extracting(Row::id).contains(spoken).doesNotContain(written);
        assertThat(speaking.getContent()).extracting(Row::skill).containsOnly("SPEAKING");
        assertThat(both.getContent()).extracting(Row::id).contains(written, spoken);
        assertThat(both.getTotalElements()).isEqualTo(writing.getTotalElements() + speaking.getTotalElements());
    }

    @Test
    void staffNeverSeeTheirOwnAnswerEvenAsTheAuthorOrTheHolder() {
        UUID own = grading(answer(me), 1, "NEEDS_REVIEW", me, me, BASE);
        UUID held = grading(answer(me), 1, "NEEDS_REVIEW", me, other, BASE);
        jdbc.sql("""
                insert into answer_review_assignments (id, grading_id, reviewer_id, assigned_by, note, created_at)
                values (:id, :grading, :reviewer, :reviewer, 'note', :at)
                """).param("id", UUID.randomUUID()).param("grading", held).param("reviewer", me)
                .param("at", SqlTime.at(BASE)).update();

        assertThat(mine(AnswerGradingStatus.NEEDS_REVIEW).getContent()).extracting(Row::id).doesNotContain(own, held);
        assertThat(query.find(own, me, false)).get().extracting(Row::visible).isEqualTo(false);
    }

    @Test
    void staffSeeEveryCompletedGradingTheAiOnesToo() {
        UUID marked = grading(answer(learner), 1, "COMPLETED", learner, other, BASE);
        completedBy(marked, me);
        UUID byOther = grading(answer(learner), 1, "COMPLETED", learner, me, BASE);
        completedBy(byOther, other);
        UUID byAi = grading(answer(learner), 1, "COMPLETED", learner, me, BASE);

        assertThat(mine(AnswerGradingStatus.COMPLETED).getContent()).extracting(Row::id).contains(marked, byOther,
                byAi);
    }

    @Test
    void anAdministratorSeesTheWholeQueueIncludingTheirOwnAnswers() {
        UUID early = waiting(null, BASE);
        UUID held = waiting(other, BASE.plusSeconds(1));
        assign(held, other, true);
        UUID own = grading(answer(me), 1, "NEEDS_REVIEW", me, other, BASE.plusSeconds(2));

        Page<Row> page = query.page(me, true, AnswerGradingStatus.NEEDS_REVIEW, null, 0, 100);

        assertThat(page.getContent()).extracting(Row::id).startsWith(own, held, early);
        assertThat(row(page, held).assignedTo()).isEqualTo(other);
        assertThat(query.find(held, me, false)).get().extracting(Row::visible).isEqualTo(true);
        assertThat(query.find(own, me, true)).get().extracting(Row::visible).isEqualTo(true);
    }

    @Test
    void pagesListTheNewestFirstThenByIdAndCountEverythingTheCallerMaySee() {
        UUID oldest = waiting(me, BASE);
        UUID tieA = waiting(me, BASE.plusSeconds(60));
        UUID tieB = waiting(me, BASE.plusSeconds(60));
        UUID newer = waiting(me, BASE.plusSeconds(120));
        UUID newest = waiting(me, BASE.plusSeconds(180));
        var tied = java.util.stream.Stream.of(tieA, tieB)
                // Postgres orders uuids as unsigned bytes, which is the order of their hex text, not UUID.compareTo;
                // the page lists them from the highest id down.
                .sorted(java.util.Comparator.comparing(UUID::toString).reversed()).toList();

        Page<Row> first = query.page(me, false, AnswerGradingStatus.NEEDS_REVIEW, null, 0, 2);
        Page<Row> second = query.page(me, false, AnswerGradingStatus.NEEDS_REVIEW, null, 1, 2);
        Page<Row> third = query.page(me, false, AnswerGradingStatus.NEEDS_REVIEW, null, 2, 2);

        // Staff read the whole queue now, so rows another test left behind may follow these five; these lead it.
        assertThat(first.getTotalElements()).isGreaterThanOrEqualTo(5);
        assertThat(first.getContent()).extracting(Row::id).containsExactly(newest, newer);
        assertThat(second.getContent()).extracting(Row::id).containsExactly(tied.get(0), tied.get(1));
        assertThat(third.getContent()).extracting(Row::id).startsWith(oldest);
    }

    @Test
    void aSingleGradingCarriesEveryFieldAndOlderRevisionsCanBeOpened() {
        UUID answer = answer(learner);
        UUID older = grading(answer, 1, "COMPLETED", learner, other, BASE);
        completedBy(older, me);
        grading(answer, 2, "COMPLETED", learner, other, BASE.plusSeconds(60));

        Row row = query.find(older, me, false).orElseThrow();

        assertThat(row.visible()).isTrue();
        assertThat(row.answerId()).isEqualTo(answer);
        assertThat(row.submittedBy()).isEqualTo(learner);
        assertThat(row.skill()).isEqualTo("WRITING");
        assertThat(row.revision()).isEqualTo(1);
        assertThat(row.status()).isEqualTo("COMPLETED");
        assertThat(row.answerText()).isEqualTo("essay");
        assertThat(row.overall()).isEqualByComparingTo("6.0");
        assertThat(row.report()).contains("TASK_RESPONSE");
        assertThat(row.reviewerId()).isEqualTo(me);
        assertThat(row.note()).isEqualTo("ok");
        assertThat(row.createdAt()).isEqualTo(BASE);
        assertThat(row.gradedAt()).isEqualTo(BASE);
        assertThat(query.find(UUID.randomUUID(), me, false)).isEmpty();
    }

    @Test
    void anAiDraftIsReadBackWithoutBecomingTheResult() {
        UUID id = waiting(me, BASE);
        jdbc.sql("""
                update answer_gradings set ai_report = cast(:report as jsonb), ai_overall = 6.0, ai_drafted_at = now()
                where id = :id
                """).param("report", REPORT).param("id", id).update();

        Row row = query.find(id, me, false).orElseThrow();

        assertThat(row.aiReport()).contains("TASK_RESPONSE");
        assertThat(row.aiOverall()).isEqualByComparingTo("6.0");
        assertThat(row.aiDraftedAt()).isNotNull();
        assertThat(row.report()).isNull();
        assertThat(row.overall()).isNull();
        assertThat(row.gradedAt()).isNull();
    }

    @Test
    void theDraftColumnsAreAllOrNothingAndKeepTheMarkingScale() {
        UUID half = waiting(me, BASE);
        UUID partial = waiting(me, BASE.plusSeconds(1));

        assertThatThrownBy(() -> jdbc.sql("update answer_gradings set ai_overall = 6.0 where id = :id")
                .param("id", partial).update()).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("""
                update answer_gradings set ai_report = cast(:report as jsonb), ai_overall = 6.3, ai_drafted_at = now()
                where id = :id
                """).param("report", REPORT).param("id", half).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private void job(UUID grading, String scope) {
        jdbc.sql("""
                insert into ai_jobs (id, job_type, target_type, target_id, status, provider_name, model_name,
                    prompt_version, input_payload, idempotency_key, queue_scope)
                values (:id, 'ANSWER_GRADING', 'ANSWER_GRADING', :grading, 'FAILED', 'p', 'm', 'v', cast('{}' as jsonb),
                    :key, :scope)
                """).param("id", UUID.randomUUID()).param("grading", grading)
                .param("key", "backfill-test:" + UUID.randomUUID()).param("scope", scope).update();
    }

    @Test
    void theBackfillFindsOnlyWhatWaitsForAPersonWithNoDraftNoHolderAndNoJobInThisQueue() {
        UUID untouched = waiting(me, BASE);
        UUID drafted = waiting(me, BASE);
        jdbc.sql("""
                update answer_gradings set ai_report = cast(:report as jsonb), ai_overall = 6.0, ai_drafted_at = :at
                where id = :id
                """).param("report", REPORT).param("at", SqlTime.at(BASE)).param("id", drafted).update();
        UUID held = waiting(me, BASE);
        assign(held, other, true);
        UUID triedHere = waiting(me, BASE);
        job(triedHere, "backfill-test-scope");
        UUID triedElsewhere = waiting(me, BASE);
        job(triedElsewhere, "another-scope");
        UUID tooFresh = waiting(me, BASE.plusSeconds(600));
        UUID marked = grading(answer(learner), 1, "COMPLETED", learner, other, BASE);

        var found = query.awaitingFirstDraft("backfill-test-scope", BASE.plusSeconds(60), 10_000);

        assertThat(found).contains(untouched, triedElsewhere).doesNotContain(drafted, held, triedHere, tooFresh,
                marked);
    }
}
