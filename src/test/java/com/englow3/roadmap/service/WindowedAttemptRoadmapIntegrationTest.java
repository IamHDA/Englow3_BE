package com.englow3.roadmap.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.exam.api.ScoredExamAttemptReader;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.service.ExamAttemptSectionService;
import com.englow3.exam.service.ExamAttemptService;
import com.englow3.roadmap.entity.LevelCheckPurpose;
import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.support.SignedIn;

/**
 * A level check whose paper has a submission window, sat section by section and scored by the real services: the
 * scoring is announced from inside the section service and the roadmap's listener takes it, with nobody on a page.
 */
class WindowedAttemptRoadmapIntegrationTest extends PostgresIntegrationTest {

    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private ExamAttemptService attempts;
    @Autowired
    private ExamAttemptSectionService sections;
    @Autowired
    private LevelCheckService levelChecks;
    @Autowired
    private ScoredExamAttemptReader reader;

    private UUID learner;
    private UUID paper;

    @BeforeEach
    void setUp() {
        learner = new LearnerFixture(jdbc).learner();
        SignedIn.as(jdbc, learner);
        ExamFixture exams = new ExamFixture(jdbc);
        paper = exams.publishedExam("Windowed level check " + learner, learner);
        jdbc.sql("""
                update exams set exam_type = 'LEVEL_CHECK', published_at = now(), submission_window_seconds = 604800
                 where id = :id
                """).param("id", paper).update();
        choiceSection(exams, 1, "READING");
        choiceSection(exams, 2, "LISTENING");
        UUID speaking = exams.questionSet(exams.part(exams.section(paper, 3, "SPEAKING"), 1, "Part 1"), 1);
        jdbc.sql("""
                insert into questions (id, question_set_id, question_type, content, difficulty_level, skill_type,
                                       order_no, max_raw_score, explanation, rubric_notes, task_type)
                values (:id, :set, 'SPOKEN_RESPONSE', 'Talk about your town', 'MEDIUM', 'SPEAKING', 1, 9, 'None',
                        'Fluency', 'PART_1')
                """).param("id", UUID.randomUUID()).param("set", speaking).update();
    }

    @AfterEach
    void signOut() {
        SignedIn.out();
    }

    /** Two choice questions, each with one right and one wrong option. */
    private void choiceSection(ExamFixture exams, int orderNo, String sectionType) {
        UUID set = exams.questionSet(exams.part(exams.section(paper, orderNo, sectionType), 1, "Part 1"), 1);
        for (int number = 1; number <= 2; number++) {
            UUID question = exams.question(set, number, sectionType + " " + number);
            exams.option(question, 1, "Right", true);
            exams.option(question, 2, "Wrong", false);
        }
    }

    /** Every question of the section answered with its right option, or with its wrong one. */
    private SubmitExamAttemptCommand answers(UUID attempt, String sectionType, boolean right) {
        List<SubmittedAnswer> answers = jdbc
                .sql("""
                        select q.id as question_id,
                               (select o.id from question_options o where o.question_id = q.id and o.is_correct = :right) as option_id
                          from questions q
                          join question_sets qs on qs.id = q.question_set_id
                          join section_parts sp on sp.id = qs.section_part_id
                          join exam_sections es on es.id = sp.exam_section_id
                         where es.exam_id = :paper and es.section_type = :type
                        """)
                .param("paper", paper).param("type", sectionType).param("right", right)
                .query((rs, row) -> new SubmittedAnswer(rs.getObject("question_id", UUID.class),
                        List.of(rs.getObject("option_id", UUID.class))))
                .list();
        return new SubmitExamAttemptCommand(attempt, answers);
    }

    @Test
    void aLevelCheckOfAPaperWithASubmissionWindowCompletesWhenItsAttemptIsScored() {
        var check = levelChecks.start(LevelCheckPurpose.ONBOARDING, null);
        assertThat(check.examId()).isEqualTo(paper);
        levelChecks.skipSpeaking(check.id());
        UUID attempt = attempts.start(paper).id();

        sections.openSection(attempt, SectionType.READING);
        sections.submitSection(answers(attempt, "READING", true), SectionType.READING);
        sections.openSection(attempt, SectionType.LISTENING);
        sections.submitSection(answers(attempt, "LISTENING", false), SectionType.LISTENING);
        assertThat(levelChecks.get(check.id()).status()).as("the attempt is not scored yet").hasToString("IN_PROGRESS");
        sections.skipSection(attempt, SectionType.SPEAKING);

        assertThat(jdbc.sql("select status from exam_attempts where id = :id").param("id", attempt).query(String.class)
                .single()).isEqualTo("SCORED");
        // Read from the table, not through the service: reading a level check catches it up by itself, and this is
        // about what the announcement did.
        assertThat(jdbc.sql("select status from level_checks where id = :id").param("id", check.id())
                .query(String.class).single()).isEqualTo("COMPLETED");
        assertThat(jdbc.sql("select exam_attempt_id from level_checks where id = :id").param("id", check.id())
                .query(UUID.class).single()).isEqualTo(attempt);
        assertThat(jdbc.sql("select current_level from learner_profiles where user_id = :id").param("id", learner)
                .query(String.class).single()).isEqualTo(levelChecks.get(check.id()).resultLevel().name());
    }

    /** What the roadmap and level checks are given of such an attempt: nothing null that they rely on. */
    @Test
    void theRoadmapsReaderGivesAScoredWindowedAttemptWithItsSectionsAndNoConvertedScore() {
        UUID attempt = attempts.start(paper).id();
        sections.openSection(attempt, SectionType.READING);
        sections.submitSection(answers(attempt, "READING", true), SectionType.READING);
        sections.openSection(attempt, SectionType.LISTENING);
        sections.submitSection(answers(attempt, "LISTENING", true), SectionType.LISTENING);
        sections.skipSection(attempt, SectionType.SPEAKING);

        var sitting = reader.read(attempt, learner).orElseThrow();

        assertThat(sitting.scored()).isTrue();
        assertThat(sitting.full()).isTrue();
        assertThat(sitting.scoredAt()).isNotNull();
        assertThat(sitting.scorePercentage()).isNotNull();
        assertThat(sitting.convertedScore()).isNull();
        assertThat(sitting.sections()).extracting(ScoredExamAttemptReader.SectionScore::sectionType)
                .containsExactly("READING", "LISTENING", "SPEAKING");
        assertThat(sitting.sections().get(0).awarded()).isEqualByComparingTo("2");
        assertThat(sitting.sections().get(2).awarded()).isEqualByComparingTo("0");
        assertThat(sitting.sections().get(2).max()).isEqualByComparingTo("9");
        assertThat(reader.latestFullSitting(paper, learner, sitting.startedAt()).orElseThrow().attemptId())
                .isEqualTo(attempt);
    }
}
