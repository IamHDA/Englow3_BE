package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.englow3.exam.dto.command.StartExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.SectionType;
import com.englow3.grading.dto.command.CorrectGradingCommand;
import com.englow3.grading.dto.command.MarkGradingCommand;
import com.englow3.grading.service.AnswerGradingService;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.support.ExamFixture;
import com.englow3.support.IeltsExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.support.SignedIn;

/**
 * An IELTS learner's four-section attempt through the real services: the learner's profile gets the provisional band
 * when Listening and Reading are in, the overall one when Writing is marked, and the corrected one after a revision.
 */
class IeltsAttemptPlacementIntegrationTest extends PostgresIntegrationTest {

    private static final String WRITING_REPORT = """
            {"criteria":[{"key":"TASK_RESPONSE","score":%1$s,"feedback":"a"},
            {"key":"COHERENCE_COHESION","score":%1$s,"feedback":"b"},
            {"key":"LEXICAL_RESOURCE","score":%1$s,"feedback":"c"},
            {"key":"GRAMMATICAL_RANGE","score":%1$s,"feedback":"d"}],
            "summary":"Clear position","strengths":[],"improvements":[]}
            """;

    @Autowired
    private ExamAttemptService attempts;

    @Autowired
    private ExamAttemptSectionService sections;

    @Autowired
    private AnswerGradingService grading;

    @Autowired
    private JdbcClient jdbc;

    @MockitoBean
    private ObjectStorageClient storage;

    private UUID author;
    private UUID learner;
    private UUID attemptId;
    private final List<UUID> listeningAndReading = new ArrayList<>();
    private UUID task1;
    private UUID task2;

    @BeforeEach
    void anIeltsPaperOfFourSectionsAndAnIeltsLearner() {
        LearnerFixture learners = new LearnerFixture(jdbc);
        author = learners.staff("Author");
        learner = learners.learner();
        jdbc.sql("update users set onboarding_step = 'CURRENT_LEVEL' where id = :id").param("id", learner).update();
        jdbc.sql("""
                insert into learner_profiles (id, user_id, target_certificate_type)
                values (:id, :user, 'IELTS')
                """).param("id", UUID.randomUUID()).param("user", learner).update();

        ExamFixture exams = new ExamFixture(jdbc);
        UUID examId = exams.publishedExam("IELTS four sections " + UUID.randomUUID(), author);
        listeningAndReading.addAll(IeltsExamFixture.populate(jdbc, examId));
        jdbc.sql("update exams set submission_window_seconds = 604800 where id = :id").param("id", examId).update();
        UUID writing = exams.section(examId, 3, "WRITING");
        UUID speaking = exams.section(examId, 4, "SPEAKING");
        UUID writingSet = exams.questionSet(exams.part(writing, 1, "Writing"), 1);
        task1 = exams.responseQuestion(writingSet, 1, "WRITTEN_RESPONSE", "TASK_1");
        task2 = exams.responseQuestion(writingSet, 2, "WRITTEN_RESPONSE", "TASK_2");
        exams.responseQuestion(exams.questionSet(exams.part(speaking, 1, "Speaking"), 1), 1, "SPOKEN_RESPONSE",
                "PART_2");

        SignedIn.as(jdbc, learner);
        attemptId = attempts.start(StartExamAttemptCommand.full(examId)).id();
    }

    @AfterEach
    void signOut() {
        SignedIn.out();
    }

    private void handIn(SectionType type, List<SubmittedAnswer> answers) {
        sections.openSection(attemptId, type);
        sections.submitSection(new SubmitExamAttemptCommand(attemptId, answers), type);
    }

    private BigDecimal profileBand() {
        return jdbc.sql("select current_score from learner_profiles where user_id = :u").param("u", learner)
                .query(BigDecimal.class).single();
    }

    private UUID answerOf(UUID question) {
        return jdbc.sql("select id from attempt_answers where question_id = :q and exam_attempt_id = :a")
                .param("q", question).param("a", attemptId).query(UUID.class).single();
    }

    private void mark(UUID question, int revision, String score) {
        SignedIn.as(jdbc, author, "STAFF");
        grading.markByReviewer(new MarkGradingCommand(answerOf(question), revision, author,
                WRITING_REPORT.formatted(score), null, "Marked"));
        SignedIn.as(jdbc, learner);
    }

    private BigDecimal overallBand() {
        return jdbc.sql("select converted_score from exam_attempts where id = :id").param("id", attemptId)
                .query(BigDecimal.class).single();
    }

    @Test
    void recordsTheProvisionalBandThenTheOverallBandThenTheCorrectedOne() {
        // 30 of 40 right in each: band 7.0 in both.
        List<SubmittedAnswer> listening = new ArrayList<>();
        List<SubmittedAnswer> reading = new ArrayList<>();
        for (int i = 0; i < listeningAndReading.size(); i++) {
            SubmittedAnswer answer = new SubmittedAnswer(listeningAndReading.get(i), List.of(),
                    i % 40 < 30 ? "museum" : "musuem");
            (i < 40 ? listening : reading).add(answer);
        }

        handIn(SectionType.LISTENING, listening);
        assertThat(jdbc.sql("select count(*) from learner_profiles where user_id = :u and current_score is not null")
                .param("u", learner).query(Long.class).single()).isZero();
        handIn(SectionType.READING, reading);

        assertThat(profileBand()).isEqualByComparingTo("7.0");
        assertThat(jdbc.sql("select onboarding_step from users where id = :u").param("u", learner).query(String.class)
                .single()).isEqualTo("LEARNING_GOAL");
        assertThat(jdbc.sql("select placement_attempt_id from learner_profiles where user_id = :u").param("u", learner)
                .query(UUID.class).single()).isEqualTo(attemptId);

        handIn(SectionType.WRITING, List.of(new SubmittedAnswer(task1, List.of(), "Chart essay"),
                new SubmittedAnswer(task2, List.of(), "Opinion essay")));
        handIn(SectionType.SPEAKING, List.of());
        mark(task1, 1, "5");
        mark(task2, 1, "5");

        assertThat(sections.inspect(attemptId).status()).isEqualTo(ExamAttemptStatus.SCORED);
        BigDecimal overall = overallBand();
        assertThat(overall).isNotNull().isNotEqualByComparingTo("7.0");
        assertThat(profileBand()).isEqualByComparingTo(overall);

        SignedIn.as(jdbc, author, "STAFF");
        grading.correct(
                new CorrectGradingCommand(answerOf(task2), 1, author, WRITING_REPORT.formatted("9"), "Rechecked"));
        SignedIn.as(jdbc, learner);

        assertThat(overallBand()).isGreaterThan(overall);
        assertThat(profileBand()).isEqualByComparingTo(overallBand());
    }
}
