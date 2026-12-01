package com.englow3.exam;

import static org.assertj.core.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import com.englow3.support.*;
import com.englow3.exam.service.*;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.grading.service.GradingReviewService;
import com.englow3.shared.error.*;

class ExamSectionIntegrationTest extends PostgresIntegrationTest {
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ExamAttemptService attempts;
    @Autowired
    ExamSectionService sections;
    @Autowired
    GradingReviewService reviews;
    UUID learner, exam, question, attempt;
    static final String REPORT = """
            {"criteria":[{"key":"TASK_RESPONSE","score":6,"feedback":"Task evidence"},{"key":"COHERENCE_COHESION","score":6,"feedback":"Structure"},
            {"key":"LEXICAL_RESOURCE","score":6,"feedback":"Vocabulary"},{"key":"GRAMMATICAL_RANGE","score":6,"feedback":"Grammar"}],
            "summary":"Feedback","strengths":[],"improvements":[]}
            """;

    @BeforeEach
    void setup() {
        var learners = new LearnerFixture(jdbc);
        learner = learners.learner();
        var fixture = new ExamFixture(jdbc);
        exam = fixture.publishedExam("Section test " + UUID.randomUUID(), learners.learner());
        jdbc.sql("update exams set submission_window_seconds=604800,max_raw_score=9 where id=:id").param("id", exam)
                .update();
        UUID section = fixture.section(exam, 1, "WRITING");
        jdbc.sql(
                "update exam_sections set max_raw_score=9,is_scored_by_criteria=true,time_limit_seconds=60 where id=:id")
                .param("id", section).update();
        UUID set = fixture.questionSet(fixture.part(section, 1, "Essay"), 1);
        question = UUID.randomUUID();
        jdbc.sql(
                "insert into questions(id,question_set_id,question_type,content,difficulty_level,skill_type,order_no,max_raw_score,rubric_notes,minimum_words) values(:id,:set,'WRITTEN_RESPONSE','Discuss transport.','MEDIUM','WRITING',1,9,'Evaluate evidence.',150)")
                .param("id", question).param("set", set).update();
        SignedIn.as(jdbc, learner);
        attempt = attempts.start(exam).id();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void writingFlowsFromVersionedDraftThroughAssignedReviewIntoTheSameExamAttempt() {
        assertThat(sections.inspect(attempt).sectioned()).isTrue();
        sections.open(attempt, "WRITING");
        var saved = sections.save(attempt, "WRITING", 0,
                List.of(new SubmittedAnswer(question, List.of(), "Draft essay")));
        assertThat(saved.draftVersion()).isEqualTo(1);
        var sent = sections.submit(attempt, "WRITING",
                List.of(new SubmittedAnswer(question, List.of(), "Submitted essay")));
        assertThat(sent.status()).isEqualTo("AWAITING_GRADES");
        UUID grading = jdbc.sql(
                "select g.id from answer_gradings g join attempt_answers a on a.id=g.answer_id where a.exam_attempt_id=:id")
                .param("id", attempt).query(UUID.class).single();
        UUID staff = new LearnerFixture(jdbc).learner();
        jdbc.sql("update users set role='STAFF' where id=:id").param("id", staff).update();
        SignedIn.as(jdbc, staff, "STAFF");
        reviews.assign(grading, 1, null, staff, "Claim for review");
        reviews.review(grading, 1, REPORT, null, "Review with evidence");
        SignedIn.as(jdbc, learner);
        var result = sections.inspect(attempt);
        assertThat(result.status()).isEqualTo("SCORED");
        assertThat(result.answers()).hasSize(1);
        assertThat(result.answers().getFirst().rawScore()).isEqualByComparingTo("6");
        assertThat(jdbc.sql(
                "select count(*) from attempt_answer_criterion_scores c join attempt_answers a on a.id=c.attempt_answer_id where a.exam_attempt_id=:id")
                .param("id", attempt).query(Long.class).single()).isEqualTo(4);
        assertThat(sections.submit(attempt, "WRITING", List.of()).status()).isEqualTo("SCORED");
    }

    @Test
    void rejectsClosedSectionsStaleDraftVersionsAndAnswersFromAnotherSection() {
        assertThatThrownBy(() -> sections.save(attempt, "WRITING", 0, List.of())).isInstanceOf(ConflictException.class);
        sections.open(attempt, "WRITING");
        sections.save(attempt, "WRITING", 0, List.of());
        assertThatThrownBy(() -> sections.save(attempt, "WRITING", 0, List.of())).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> sections.submit(attempt, "WRITING",
                List.of(new SubmittedAnswer(UUID.randomUUID(), List.of(), "x"))))
                        .isInstanceOf(BadRequestException.class);
    }

    @Test
    void expiredSectionUsesTheLastAcceptedDraftAndIgnoresLateClientEdits() {
        sections.open(attempt, "WRITING");
        sections.save(attempt, "WRITING", 0,
                List.of(new SubmittedAnswer(question, List.of(), "Accepted before deadline")));
        jdbc.sql(
                "update attempt_section_results set started_at=now()-interval '2 minutes',expires_at=now()-interval '1 minute' where exam_attempt_id=:id")
                .param("id", attempt).update();
        sections.submit(attempt, "WRITING", List.of(new SubmittedAnswer(question, List.of(), "Late cheating edit")));
        assertThat(jdbc.sql("select text_answer from attempt_answers where exam_attempt_id=:id").param("id", attempt)
                .query(String.class).single()).isEqualTo("Accepted before deadline");
    }

    @Test
    void aDifferentLearnerCannotReadOrOpenTheAttempt() {
        SignedIn.as(jdbc, new LearnerFixture(jdbc).learner());
        assertThatThrownBy(() -> sections.inspect(attempt)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> sections.open(attempt, "WRITING")).isInstanceOf(NotFoundException.class);
    }
}
