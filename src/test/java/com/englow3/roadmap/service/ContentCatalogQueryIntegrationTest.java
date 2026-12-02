package com.englow3.roadmap.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.roadmap.entity.CefrLevel;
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
