package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

import com.englow3.exam.api.ExamSittingScored;
import com.englow3.exam.dto.command.StartExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.dto.result.ExamAttemptResult;
import com.englow3.exam.dto.result.SectionSittingResult;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.ExamAttemptMode;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.SectionType;
import com.englow3.grading.dto.command.MarkGradingCommand;
import com.englow3.grading.service.AnswerGradingService;
import com.englow3.shared.error.DomainException;
import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.support.SignedIn;

/**
 * A practice of Writing parts end to end against a real database and the real grading module: the sections a practice
 * is given, what it is graded on, the marks coming back from a person's marking, and what the result leaves out.
 */
@RecordApplicationEvents
class ExamProductivePracticeIntegrationTest extends PostgresIntegrationTest {

    private static final String REPORT = """
            {"criteria":[{"key":"TASK_RESPONSE","score":7,"feedback":"a"},
            {"key":"COHERENCE_COHESION","score":7,"feedback":"b"},
            {"key":"LEXICAL_RESOURCE","score":7,"feedback":"c"},
            {"key":"GRAMMATICAL_RANGE","score":7,"feedback":"d"}],
            "summary":"s","strengths":[],"improvements":[]}
            """;

    @Autowired
    private ExamAttemptService attempts;
    @Autowired
    private ExamAttemptScoringService attemptScoring;

    @Autowired
    private ExamAttemptSectionService sections;

    @Autowired
    private ExamSectionSweepService sweeper;

    @Autowired
    private AnswerGradingService grading;

    @Autowired
    private ApplicationEvents events;

    @Autowired
    private JdbcClient jdbc;

    private UUID author;
    private UUID learner;
    private UUID examId;
    private UUID listeningPart;
    private UUID taskOnePart;
    private UUID taskTwoPart;
    private UUID listeningQuestion;
    private UUID taskOneQuestion;
    private UUID taskTwoQuestion;

    @BeforeEach
    void setUp() {
        LearnerFixture learners = new LearnerFixture(jdbc);
        author = learners.staff("Author");
        learner = learners.learner();
        ExamFixture exams = new ExamFixture(jdbc);

        examId = exams.publishedExam("Productive practice " + UUID.randomUUID(), author);
        UUID listening = exams.section(examId, 1, "LISTENING");
        UUID writing = exams.section(examId, 2, "WRITING");
        listeningPart = exams.part(listening, 1, "Part 1");
        taskOnePart = exams.part(writing, 1, "Task 1");
        taskTwoPart = exams.part(writing, 2, "Task 2");

        listeningQuestion = exams.question(exams.questionSet(listeningPart, 1), 1, "What is the man doing?");
        exams.option(listeningQuestion, 1, "Reading", true);
        taskOneQuestion = essay(exams.questionSet(taskOnePart, 1), "TASK_1", "Describe the chart");
        taskTwoQuestion = essay(exams.questionSet(taskTwoPart, 1), "TASK_2", "Discuss both views");

        SignedIn.as(jdbc, learner);
    }

    @AfterEach
    void signOut() {
        SignedIn.out();
    }

    private UUID essay(UUID set, String taskType, String content) {
        UUID question = UUID.randomUUID();
        jdbc.sql("""
                insert into questions (id, question_set_id, question_type, content, difficulty_level, skill_type,
                                       order_no, max_raw_score, explanation, rubric_notes, minimum_words, task_type)
                values (:id, :set, 'WRITTEN_RESPONSE', :content, 'MEDIUM', 'WRITING', 1, 10, 'None',
                        'Band 7 needs a position', 150, :taskType)
                """).param("id", question).param("set", set).param("content", content).param("taskType", taskType)
                .update();
        return question;
    }

    private ExamAttemptResult practise(UUID... parts) {
        return attempts.start(new StartExamAttemptCommand(examId, ExamAttemptMode.PRACTICE, Set.of(parts), null, null));
    }

    private SubmitExamAttemptCommand handIn(UUID attemptId, UUID question, String text) {
        return new SubmitExamAttemptCommand(attemptId, List.of(new SubmittedAnswer(question, List.of(), text)));
    }

    private long count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Long.class).single();
    }

    @Test
    void aWritingPracticeIsGivenOnlyTheWritingSectionOutOfTheChosenPartAndADeadline() {
        ExamAttemptResult started = practise(taskTwoPart);

        assertThat(started.mode()).isEqualTo(ExamAttemptMode.PRACTICE);
        assertThat(started.questionCount()).isEqualTo(1);
        assertThat(started.maxRawScore()).isEqualByComparingTo("10");
        assertThat(started.parts()).extracting(ExamAttemptResult.AttemptPart::title).containsExactly("Task 2");
        assertThat(started.sections()).singleElement().satisfies(section -> {
            assertThat(section.sectionType()).isEqualTo(SectionType.WRITING);
            assertThat(section.status()).isEqualTo(AttemptSectionStatus.NOT_STARTED);
            assertThat(section.maxRawScore()).isEqualByComparingTo("10");
            assertThat(section.questionCount()).isEqualTo(1);
        });
        assertThat(
                count("select count(*) from exam_attempts where id = :id and deadline_at = expires_at", started.id()))
                        .isEqualTo(1);
        assertThat(count("select count(*) from attempt_section_results where exam_attempt_id = :id", started.id()))
                .isEqualTo(1);
        assertThat(attempts.activeAttempt(examId, ExamAttemptMode.PRACTICE).orElseThrow().sections()).hasSize(1);
    }

    @Test
    void aPracticeOfListeningPartsOnlyStaysWholeWithNoSectionsAndNoDeadline() {
        ExamAttemptResult started = practise(listeningPart);

        assertThat(started.sections()).isEmpty();
        assertThat(count("select count(*) from exam_attempts where id = :id and deadline_at is null", started.id()))
                .isEqualTo(1);
        assertThat(count("select count(*) from attempt_section_results where exam_attempt_id = :id", started.id()))
                .isZero();
    }

    @Test
    void aWritingPracticeIsHandedInMarkedAndScoredWithoutABandOrAPlacementAndAnnouncedAsNotFull() {
        ExamAttemptResult started = practise(taskTwoPart);
        sections.openSection(started.id(), SectionType.WRITING);

        assertThatThrownBy(() -> sections.submitSection(handIn(started.id(), taskOneQuestion, "Another part"),
                SectionType.WRITING)).satisfies(
                        failure -> assertThat(((DomainException) failure).getCode()).isEqualTo("QUESTION_NOT_IN_EXAM"));
        assertThat(count("select count(*) from attempt_answers where exam_attempt_id = :id", started.id())).isZero();

        SectionSittingResult handedIn = sections.submitSection(handIn(started.id(), taskTwoQuestion, "My essay"),
                SectionType.WRITING);

        assertThat(handedIn.status()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
        UUID answer = jdbc.sql("select id from attempt_answers where exam_attempt_id = :id").param("id", started.id())
                .query(UUID.class).single();
        assertThat(jdbc.sql("select question_id from attempt_answers where id = :id").param("id", answer)
                .query(UUID.class).single()).isEqualTo(taskTwoQuestion);
        assertThat(count("select count(*) from answer_gradings where answer_id = :id", answer)).isEqualTo(1);
        assertThatThrownBy(() -> attemptScoring.result(started.id())).satisfies(
                failure -> assertThat(((DomainException) failure).getCode()).isEqualTo("ATTEMPT_RESULT_NOT_READY"));

        SignedIn.as(jdbc, author, "STAFF");
        grading.markByReviewer(new MarkGradingCommand(answer, 1, author, REPORT, null, "Clear position"));
        SignedIn.as(jdbc, learner);

        ExamAttemptResult result = attemptScoring.result(started.id());
        assertThat(result.status()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(result.rawScore()).isEqualByComparingTo("7.78");
        assertThat(result.maxRawScore()).isEqualByComparingTo("10");
        assertThat(result.scorePercentage()).isEqualByComparingTo("77.80");
        assertThat(result.convertedScore()).isNull();
        assertThat(result.sections()).singleElement().satisfies(section -> {
            assertThat(section.sectionType()).isEqualTo(SectionType.WRITING);
            assertThat(section.status()).isEqualTo(AttemptSectionStatus.SUBMITTED);
            assertThat(section.rawScore()).isEqualByComparingTo("7.78");
            assertThat(section.band()).isNull();
        });
        assertThat(result.questions()).singleElement().satisfies(review -> {
            assertThat(review.questionId()).isEqualTo(taskTwoQuestion);
            assertThat(review.awardedRawScore()).isEqualByComparingTo("7.78");
            assertThat(review.textAnswer()).isEqualTo("My essay");
        });
        assertThat(count("select count(*) from learner_profiles where placement_attempt_id = :id", started.id()))
                .isZero();
        assertThat(events.stream(ExamSittingScored.class).filter(event -> event.attemptId().equals(started.id())))
                .singleElement().satisfies(event -> assertThat(event.fullMode()).isFalse());
        // The band and the criteria stay with grading.
        assertThat(count("select count(*) from answer_gradings where answer_id = :id and status = 'COMPLETED'", answer))
                .isEqualTo(1);
    }

    @Test
    void theSweepHandsInTheDraftOfAPracticeSectionPastItsClockOnTheChosenPartOnly() {
        ExamAttemptResult started = practise(taskTwoPart);
        sections.openSection(started.id(), SectionType.WRITING);
        jdbc.sql("""
                update attempt_section_results
                   set started_at = now() - interval '3 hours', expires_at = now() - interval '2 hours'
                 where exam_attempt_id = :id
                """).param("id", started.id()).update();
        jdbc.sql("""
                insert into exam_attempt_drafts (attempt_id, answers, revision, saved_at)
                values (:attempt, cast(:answers as jsonb), 2, now() - interval '150 minutes')
                """).param("attempt", started.id()).param("answers", """
                [{"questionId":"%s","selectedOptionIds":[],"textAnswer":"Not mine"},
                 {"questionId":"%s","selectedOptionIds":[],"textAnswer":"What I had typed"}]
                """.formatted(taskOneQuestion, taskTwoQuestion)).update();

        sweeper.sweep(started.id());

        assertThat(jdbc.sql("select status from attempt_section_results where exam_attempt_id = :id")
                .param("id", started.id()).query(String.class).single()).isEqualTo("SUBMITTED");
        assertThat(jdbc.sql("select question_id from attempt_answers where exam_attempt_id = :id")
                .param("id", started.id()).query(UUID.class).list()).containsExactly(taskTwoQuestion);
        assertThat(jdbc.sql("select text_answer from attempt_answers where exam_attempt_id = :id")
                .param("id", started.id()).query(String.class).single()).isEqualTo("What I had typed");
        assertThat(count("""
                select count(*) from answer_gradings g join attempt_answers a on a.id = g.answer_id
                 where a.exam_attempt_id = :id
                """, started.id())).isEqualTo(1);
        assertThat(jdbc.sql("select status from exam_attempts where id = :id").param("id", started.id())
                .query(String.class).single()).isEqualTo("AWAITING_GRADES");
    }

    /**
     * The fixture section has no limit of its own, so it runs on the paper's hour; the practice's ten minutes cap it.
     */
    @Test
    void aTimedPracticeNeverGivesASectionMoreThanTheTimeItHasLeft() {
        ExamAttemptResult started = attempts
                .start(new StartExamAttemptCommand(examId, ExamAttemptMode.PRACTICE, Set.of(taskOnePart), 10, null));

        SectionSittingResult opened = sections.openSection(started.id(), SectionType.WRITING);

        assertThat(started.timeLimitSeconds()).isEqualTo(600);
        assertThat(opened.sections()).singleElement().satisfies(section -> {
            assertThat(section.status()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
            assertThat(section.expiresAt()).isCloseTo(started.expiresAt(),
                    org.assertj.core.api.Assertions.within(1, java.time.temporal.ChronoUnit.MILLIS));
        });
    }
}
