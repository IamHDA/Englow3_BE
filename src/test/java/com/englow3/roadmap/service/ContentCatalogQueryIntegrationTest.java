package com.englow3.roadmap.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.entity.RoadmapContentKind;
import com.englow3.roadmap.helper.RoadmapPlan.Candidate;
import com.englow3.roadmap.query.ContentCatalogQuery;
import com.englow3.roadmap.helper.RoadmapPlan.MockPaper;
import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;

class ContentCatalogQueryIntegrationTest extends PostgresIntegrationTest {
    @Test
    @org.springframework.transaction.annotation.Transactional
    void refusesScoreMilestonesWhenToeicReferenceDataIsMissing() {
        jdbc.sql("delete from score_conversions where certificate_type='TOEIC'").update();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> catalog.mockPapers("TOEIC"))
                .isInstanceOf(com.englow3.shared.error.ConflictException.class).hasMessageContaining("conversion");
    }

    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private ContentCatalogQuery catalog;

    /** An IELTS learner gets general practice and IELTS practice, never TOEIC practice. */
    @Test
    void offersGeneralContentAndTheLearnersOwnCertificateOnly() {
        LearnerFixture fixture = new LearnerFixture(jdbc);
        UUID author = fixture.learner();
        UUID general = level(fixture.publishedQuiz("General " + author, author), "quizzes", null);
        UUID ielts = level(fixture.publishedQuiz("IELTS " + author, author), "quizzes", "IELTS");
        UUID toeic = level(fixture.publishedQuiz("TOEIC " + author, author), "quizzes", "TOEIC");
        UUID toeicLesson = level(fixture.publishedDictationLesson("TOEIC lesson " + author, author),
                "dictation_lessons", "TOEIC");
        UUID ieltsLesson = level(fixture.publishedDictationLesson("IELTS lesson " + author, author),
                "dictation_lessons", "IELTS");

        var offered = catalog.candidates(CefrLevel.C2, CefrLevel.C2, "IELTS", 500).stream().map(Candidate::id).toList();

        assertThat(offered).contains(general, ielts, ieltsLesson).doesNotContain(toeic, toeicLesson);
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

        var ielts = catalog.mockPapers("IELTS").stream().map(MockPaper::id).toList();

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

        var offered = catalog.candidates(CefrLevel.A1, CefrLevel.C2, "IELTS", 500);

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
        assertThat(catalog.examIdsOfParts(java.util.List.of(task1, speaking, UUID.randomUUID())))
                .containsOnly(java.util.Map.entry(task1, paper), java.util.Map.entry(speaking, paper));

        for (String certificate : new String[] { "TOEIC", null }) {
            assertThat(catalog.candidates(CefrLevel.A1, CefrLevel.C2, certificate, 500))
                    .as("certificate %s", certificate).noneMatch(c -> c.kind() == RoadmapContentKind.EXAM_PART);
        }
    }

    /**
     * Published translation sets at the stage's levels (or with none) are offered to every learner, with minutes from
     * their sentence count; drafts and sets at other levels are not.
     */
    @Test
    void offersPublishedTranslationSetsAtTheStagesLevels() {
        LearnerFixture fixture = new LearnerFixture(jdbc);
        UUID author = fixture.learner();
        UUID set = fixture.translationSet("C1 translation " + author, author, "PUBLISHED", "C1");
        for (int i = 1; i <= 4; i++) {
            fixture.translationItem(set, i);
        }
        UUID longSet = fixture.translationSet("Long translation " + author, author, "PUBLISHED", "C1");
        for (int i = 1; i <= 20; i++) {
            fixture.translationItem(longSet, i);
        }
        UUID general = fixture.translationSet("Mixed translation " + author, author, "PUBLISHED", null);
        fixture.translationItem(general, 1);
        UUID draft = fixture.translationSet("Draft translation " + author, author, "DRAFT", "C1");
        UUID easy = fixture.translationSet("A1 translation " + author, author, "PUBLISHED", "A1");

        for (String certificate : new String[] { "IELTS", "TOEIC", null }) {
            var offered = catalog.candidates(CefrLevel.C1, CefrLevel.C1, certificate, 500).stream()
                    .filter(c -> c.kind() == RoadmapContentKind.TRANSLATION_SET).toList();

            assertThat(offered).as("certificate %s", certificate).extracting(Candidate::id)
                    .contains(set, longSet, general).doesNotContain(draft, easy);
            assertThat(offered).filteredOn(c -> c.id().equals(set)).singleElement().satisfies(c -> {
                assertThat(c.title()).isEqualTo("C1 translation " + author);
                assertThat(c.level()).isEqualTo(CefrLevel.C1);
                assertThat(c.skill()).isEqualTo("WRITING");
                assertThat(c.estimatedMinutes()).as("two minutes a sentence").isEqualTo(8);
            });
            assertThat(offered).filteredOn(c -> c.id().equals(longSet)).singleElement()
                    .satisfies(c -> assertThat(c.estimatedMinutes()).as("clamped").isEqualTo(30));
            assertThat(offered).filteredOn(c -> c.id().equals(general)).singleElement()
                    .satisfies(c -> assertThat(c.estimatedMinutes()).as("at least five").isEqualTo(5));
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
