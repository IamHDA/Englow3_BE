package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import com.englow3.ai.api.AiJobQueue;
import com.englow3.exam.dto.command.StartExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.entity.SectionType;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.shared.error.DomainException;
import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.support.SignedIn;

/**
 * AI marking of Writing and Speaking spends the learner's daily AI allowance (D-EXAM-1): opening a section is refused
 * when the allowance cannot cover its answers, and a hand-in is never refused - an answer that finds the allowance
 * spent goes to a teacher instead of the AI queue. Real database, real {@code ai} and {@code grading}.
 */
class ExamGradingAllowanceIntegrationTest extends PostgresIntegrationTest {

    @Autowired
    private ExamAttemptService attempts;

    @Autowired
    private ExamAttemptSectionService sections;

    @Autowired
    private AiJobQueue queue;

    @Autowired
    private AnswerGrader answerGrader;

    @Autowired
    private JdbcClient jdbc;

    private Object queueTarget;
    private Object graderTarget;
    private int originalLimit;
    private UUID learner;
    private UUID task1;
    private UUID task2;
    private UUID partOne;
    private UUID attemptId;

    @BeforeEach
    void aWritingAndSpeakingPaperTheLearnerHasStarted() {
        // The beans are transactional proxies; the settings live on the objects behind them.
        queueTarget = AopTestUtils.getUltimateTargetObject(queue);
        originalLimit = (int) ReflectionTestUtils.getField(queueTarget, "dailyRequestLimit");
        graderTarget = AopTestUtils.getUltimateTargetObject(answerGrader);
        ReflectionTestUtils.setField(graderTarget, "aiEnabled", true);
        ReflectionTestUtils.setField(graderTarget, "automaticWriting", true);
        ReflectionTestUtils.setField(graderTarget, "automaticSpeaking", true);

        LearnerFixture learners = new LearnerFixture(jdbc);
        UUID author = learners.staff("Author");
        learner = learners.learner();
        ExamFixture exams = new ExamFixture(jdbc);
        UUID examId = exams.publishedExam("Allowance " + UUID.randomUUID(), author);
        jdbc.sql("update exams set submission_window_seconds = 604800 where id = :id").param("id", examId).update();
        UUID writing = exams.section(examId, 1, "WRITING");
        UUID speaking = exams.section(examId, 2, "SPEAKING");
        UUID writingSet = exams.questionSet(exams.part(writing, 1, "Writing"), 1);
        UUID speakingSet = exams.questionSet(exams.part(speaking, 1, "Part 1"), 1);
        task1 = written(writingSet, 1, "TASK_1");
        task2 = written(writingSet, 2, "TASK_2");
        partOne = UUID.randomUUID();
        jdbc.sql("""
                insert into questions (id, question_set_id, question_type, content, difficulty_level, skill_type,
                                       order_no, max_raw_score, explanation, rubric_notes, task_type)
                values (:id, :set, 'SPOKEN_RESPONSE', 'Describe a place', 'MEDIUM', 'SPEAKING', 1, 10, 'None',
                        'Fluency notes', 'PART_1')
                """).param("id", partOne).param("set", speakingSet).update();

        SignedIn.as(jdbc, learner);
        attemptId = attempts.start(StartExamAttemptCommand.full(examId)).id();
    }

    @AfterEach
    void restore() {
        // The context is shared across the suite.
        ReflectionTestUtils.setField(queueTarget, "dailyRequestLimit", originalLimit);
        ReflectionTestUtils.setField(graderTarget, "aiEnabled", false);
        ReflectionTestUtils.setField(graderTarget, "automaticWriting", false);
        ReflectionTestUtils.setField(graderTarget, "automaticSpeaking", false);
        SignedIn.out();
    }

    private UUID written(UUID set, int orderNo, String taskType) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into questions (id, question_set_id, question_type, content, difficulty_level, skill_type,
                                       order_no, max_raw_score, explanation, rubric_notes, minimum_words, task_type)
                values (:id, :set, 'WRITTEN_RESPONSE', 'Write', 'MEDIUM', 'WRITING', :orderNo, 10, 'None', 'Notes', 150,
                        :taskType)
                """).param("id", id).param("set", set).param("orderNo", orderNo).param("taskType", taskType).update();
        return id;
    }

    private void limit(int limit) {
        ReflectionTestUtils.setField(queueTarget, "dailyRequestLimit", limit);
    }

    /** The learner uses some of the day's allowance on another AI feature. */
    private void spend(int calls) {
        for (int i = 0; i < calls; i++) {
            UUID target = UUID.randomUUID();
            queue.enqueueSpeechAssessment(target, "{}", "speech:" + target, "v1", learner);
        }
    }

    private String sectionStatus(String type) {
        return jdbc.sql("select status from attempt_section_results where exam_attempt_id = :id and section_type = :t")
                .param("id", attemptId).param("t", type).query(String.class).single();
    }

    private long gradingJobs() {
        return jdbc.sql("select count(*) from ai_jobs where job_type = 'ANSWER_GRADING' and requested_by_user_id = :u")
                .param("u", learner).query(Long.class).single();
    }

    private List<String> gradingStatuses() {
        return jdbc.sql("""
                select g.status from answer_gradings g join attempt_answers a on a.id = g.answer_id
                 where a.exam_attempt_id = :id order by g.status
                """).param("id", attemptId).query(String.class).list();
    }

    private void handInWriting(String task1Text, String task2Text) {
        sections.submitSection(
                new SubmitExamAttemptCommand(attemptId, List.of(new SubmittedAnswer(task1, List.of(), task1Text),
                        new SubmittedAnswer(task2, List.of(), task2Text))),
                SectionType.WRITING);
    }

    @Test
    void refusesToOpenASectionTheAllowanceCannotMarkAndChangesNothing() {
        limit(2);
        spend(1);

        assertThatThrownBy(() -> sections.openSection(attemptId, SectionType.WRITING)).satisfies(
                failure -> assertThat(((DomainException) failure).getCode()).isEqualTo("GRADING_DAILY_LIMIT_REACHED"));

        assertThat(sectionStatus("WRITING")).isEqualTo("NOT_STARTED");
        assertThat(jdbc
                .sql("select started_at from attempt_section_results where exam_attempt_id = :id "
                        + "and section_type = 'WRITING'")
                .param("id", attemptId).query(java.time.Instant.class).optional()).isEmpty();

        // One call left covers the Speaking section's single question.
        sections.openSection(attemptId, SectionType.SPEAKING);
        assertThat(sectionStatus("SPEAKING")).isEqualTo("IN_PROGRESS");
    }

    @Test
    void aHandInThatFindsTheAllowanceSpentGoesToATeacherWithNoAiJob() {
        limit(2);
        sections.openSection(attemptId, SectionType.WRITING);
        spend(2); // used on something else after the section was opened

        handInWriting("Chart summary", "My essay");

        assertThat(sectionStatus("WRITING")).isEqualTo("SUBMITTED");
        assertThat(gradingStatuses()).containsExactly("NEEDS_REVIEW", "NEEDS_REVIEW");
        assertThat(gradingJobs()).isZero();
        assertThat(queue.remainingDailyAllowance(learner)).isZero();
    }

    @Test
    void aHandInWithAllowanceLeftQueuesAnAiJobPerAnswerAndCountsThem() {
        limit(5);
        sections.openSection(attemptId, SectionType.WRITING);

        handInWriting("Chart summary", "My essay");

        assertThat(gradingStatuses()).containsExactly("QUEUED", "QUEUED");
        assertThat(gradingJobs()).isEqualTo(2);
        assertThat(queue.remainingDailyAllowance(learner)).isEqualTo(3);
    }

    @Test
    void whenTheAllowanceRunsOutMidHandInTheLastCallGoesToTheAiAndTheRestToATeacher() {
        limit(2);
        sections.openSection(attemptId, SectionType.WRITING);
        spend(1);

        handInWriting("Chart summary", "My essay");

        assertThat(gradingStatuses()).containsExactly("NEEDS_REVIEW", "QUEUED");
        assertThat(gradingJobs()).isEqualTo(1);
    }
}
