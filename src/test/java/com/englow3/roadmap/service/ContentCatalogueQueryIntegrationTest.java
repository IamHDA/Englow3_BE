package com.englow3.roadmap.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.entity.RoadmapContentKind;
import com.englow3.roadmap.helper.RoadmapPlan.Candidate;
import com.englow3.roadmap.query.ContentCatalogueQuery;
import com.englow3.roadmap.helper.RoadmapPlan.MockPaper;
import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;

class ContentCatalogueQueryIntegrationTest extends PostgresIntegrationTest {
    @Test
    @org.springframework.transaction.annotation.Transactional
    void refusesScoreMilestonesWhenToeicReferenceDataIsMissing() {
        jdbc.sql("delete from score_conversions where certificate_type='TOEIC'").update();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> catalogue.mockPapers("TOEIC"))
                .isInstanceOf(com.englow3.shared.error.ConflictException.class).hasMessageContaining("conversion");
    }

    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private ContentCatalogueQuery catalogue;

    /**
     * A level check is a paper written for the learner's first purpose, then the general paper; one the learner has not
     * sat comes before one they have. A paper for another purpose is the last resort.
     */
    @Test
    @org.springframework.transaction.annotation.Transactional
    void choosesALevelCheckPaperByTheLearnersFirstPurpose() {
        jdbc.sql("update exams set status = 'DRAFT' where exam_type = 'LEVEL_CHECK'").update();
        UUID author = new LearnerFixture(jdbc).learner();
        ExamFixture exams = new ExamFixture(jdbc);
        UUID work = levelCheck(exams, author, "WORK", 3);
        UUID general = levelCheck(exams, author, null, 2);
        UUID travel = levelCheck(exams, author, "TRAVEL", 1);

        assertThat(catalogue.levelCheckPaper("WORK", java.util.List.of())).contains(work);
        // A work learner only ever sits work papers, even once they have sat them all.
        assertThat(catalogue.levelCheckPaper("WORK", java.util.List.of(work))).contains(work);
        assertThat(catalogue.levelCheckPaper("SCHOOL", java.util.List.of())).contains(general);
        assertThat(catalogue.levelCheckPaper("SCHOOL", java.util.List.of(general))).contains(general);
        assertThat(catalogue.levelCheckPaper(null, java.util.List.of())).contains(general);

        jdbc.sql("update exams set status = 'DRAFT' where id = :id").param("id", general).update();
        assertThat(catalogue.levelCheckPaper("SCHOOL", java.util.List.of())).contains(travel);
        assertThat(catalogue.levelCheckPaper("SCHOOL", java.util.List.of(travel))).contains(work);
    }

    private UUID levelCheck(ExamFixture exams, UUID author, String purpose, int minutesAgo) {
        UUID paper = exams.publishedExam("Level check " + purpose + " " + author, author);
        jdbc.sql("""
                update exams set exam_type = 'LEVEL_CHECK', learning_purpose = :purpose,
                                 published_at = now() + interval '1 day' - make_interval(mins => :minutes)
                 where id = :id
                """).param("purpose", purpose).param("minutes", minutesAgo).param("id", paper).update();
        return paper;
    }

    /** An IELTS learner gets general practice and IELTS practice, never TOEIC practice. */
    @Test
    void offersGeneralContentAndTheLearnersOwnCertificateOnly() {
        LearnerFixture fixture = new LearnerFixture(jdbc);
        UUID author = fixture.learner();
        UUID generalLesson = level(fixture.publishedDictationLesson("General lesson " + author, author),
                "dictation_lessons", null);
        UUID toeicLesson = level(fixture.publishedDictationLesson("TOEIC lesson " + author, author),
                "dictation_lessons", "TOEIC");
        UUID ieltsLesson = level(fixture.publishedDictationLesson("IELTS lesson " + author, author),
                "dictation_lessons", "IELTS");

        var offered = catalogue.candidates(CefrLevel.C2, CefrLevel.C2, "IELTS", 500).stream().map(Candidate::id)
                .toList();

        assertThat(offered).contains(generalLesson, ieltsLesson).doesNotContain(toeicLesson);
    }

    /** An IELTS milestone is passed on the overall band, so only papers with all four sections are offered. */
    @Test
    void offersOnlyFourSectionIeltsPapersForAnIeltsMilestone() {
        UUID author = new LearnerFixture(jdbc).learner();
        ExamFixture exams = new ExamFixture(jdbc);
        UUID fourSections = ieltsMock(exams, "IELTS four sections " + author, author, "READING", "LISTENING", "WRITING",
                "SPEAKING");
        UUID listeningReadingOnly = ieltsMock(exams, "IELTS L/R " + author, author, "READING", "LISTENING");
        UUID toeic = ieltsMock(exams, "TOEIC " + author, author, "READING", "LISTENING", "WRITING", "SPEAKING");
        jdbc.sql("update exams set certificate_type = 'TOEIC' where id = :id").param("id", toeic).update();
        UUID draft = ieltsMock(exams, "IELTS draft " + author, author, "READING", "LISTENING", "WRITING", "SPEAKING");
        jdbc.sql("update exams set status = 'DRAFT' where id = :id").param("id", draft).update();

        var ielts = catalogue.mockPapers("IELTS").stream().map(MockPaper::id).toList();

        assertThat(ielts).contains(fourSections).doesNotContain(listeningReadingOnly, toeic, draft);
    }

    /**
     * D-EXAM-1 step 5d: an IELTS learner is offered the Writing/Speaking parts of published IELTS mocks; nobody else.
     */
    @Test
    void offersWritingAndSpeakingPartsOfIeltsPapersToAnIeltsLearnerOnly() {
        UUID author = new LearnerFixture(jdbc).learner();
        ExamFixture exams = new ExamFixture(jdbc);
        UUID paper = ieltsMock(exams, "IELTS ws " + author, author);
        UUID task1 = responsePart(exams, paper, "WRITING", 1, "Task 1", "WRITTEN_RESPONSE", "TASK_1");
        UUID task2 = responsePart(exams, paper, "WRITING", 2, "Task 2", "WRITTEN_RESPONSE", "TASK_2");
        UUID speaking = responsePart(exams, paper, "SPEAKING", 1, "Part 1", "SPOKEN_RESPONSE", "PART_1");
        UUID listeningPart = exams.part(exams.section(paper, 9, "LISTENING"), 1, "Listening 1");
        exams.question(exams.questionSet(listeningPart, 1), 1, "Where?");
        UUID emptyWritingPart = exams.part(exams.section(paper, 10, "WRITING"), 1, "Task without a prompt");
        UUID draftPart = responsePart(exams, ieltsMock(exams, "IELTS draft ws " + author, author), "WRITING", 1,
                "Task 1", "WRITTEN_RESPONSE", "TASK_1");
        jdbc.sql("update exams set status = 'DRAFT' where id = (select s.exam_id from exam_sections s "
                + "join section_parts p on p.exam_section_id = s.id where p.id = :id)").param("id", draftPart).update();
        UUID toeicPart = responsePart(exams, ieltsMock(exams, "TOEIC ws " + author, author), "WRITING", 1, "Task 1",
                "WRITTEN_RESPONSE", "TASK_1");
        jdbc.sql("update exams set certificate_type = 'TOEIC' where id = (select s.exam_id from exam_sections s "
                + "join section_parts p on p.exam_section_id = s.id where p.id = :id)").param("id", toeicPart).update();
        UUID levelCheckPart = responsePart(exams, ieltsMock(exams, "Level check ws " + author, author), "SPEAKING", 1,
                "Part 1", "SPOKEN_RESPONSE", "PART_1");
        jdbc.sql("update exams set exam_type = 'LEVEL_CHECK' where id = (select s.exam_id from exam_sections s "
                + "join section_parts p on p.exam_section_id = s.id where p.id = :id)").param("id", levelCheckPart)
                .update();

        var offered = catalogue.candidates(CefrLevel.A1, CefrLevel.C2, "IELTS", 500);

        var parts = offered.stream().filter(c -> c.kind() == RoadmapContentKind.EXAM_PART).toList();
        assertThat(parts).extracting(Candidate::id).contains(task1, task2, speaking).doesNotContain(listeningPart,
                emptyWritingPart, draftPart, toeicPart, levelCheckPart);
        assertThat(parts).filteredOn(c -> c.id().equals(task2)).singleElement().satisfies(c -> {
            assertThat(c.title()).isEqualTo("IELTS ws " + author + " - Task 2");
            assertThat(c.skill()).isEqualTo("WRITING");
            assertThat(c.estimatedMinutes()).isBetween(10, 60);
        });
        assertThat(parts).filteredOn(c -> c.id().equals(speaking)).singleElement()
                .satisfies(c -> assertThat(c.skill()).isEqualTo("SPEAKING"));
        assertThat(catalogue.examIdsOfParts(java.util.List.of(task1, speaking, UUID.randomUUID())))
                .containsOnly(java.util.Map.entry(task1, paper), java.util.Map.entry(speaking, paper));

        for (String certificate : new String[] { "TOEIC", null }) {
            assertThat(catalogue.candidates(CefrLevel.A1, CefrLevel.C2, certificate, 500))
                    .as("certificate %s", certificate).noneMatch(c -> c.kind() == RoadmapContentKind.EXAM_PART);
        }
    }

    /** A part of {@code paper} in a new section of {@code type}, holding one writing or speaking prompt. */
    private UUID responsePart(ExamFixture exams, UUID paper, String sectionType, int orderNo, String title,
            String questionType, String taskType) {
        UUID part = exams.part(
                exams.section(paper, 20 + orderNo + ("SPEAKING".equals(sectionType) ? 5 : 0), sectionType), 1, title);
        exams.responseQuestion(exams.questionSet(part, 1), 1, questionType, taskType);
        return part;
    }

    /** The newest published IELTS mock, with one empty section of each given type. */
    private UUID ieltsMock(ExamFixture exams, String title, UUID author, String... sectionTypes) {
        UUID exam = exams.publishedExam(title, author);
        jdbc.sql("update exams set certificate_type = 'IELTS', published_at = now() where id = :id").param("id", exam)
                .update();
        for (int i = 0; i < sectionTypes.length; i++) {
            exams.section(exam, i + 1, sectionTypes[i]);
        }
        return exam;
    }

    /** At C2 so other tests' content at lower levels does not crowd these out of the per-kind limit. */
    private UUID level(UUID id, String table, String certificate) {
        jdbc.sql("update " + table + " set target_level = 'C2', certificate_type = :certificate where id = :id")
                .param("certificate", certificate).param("id", id).update();
        return id;
    }
}
