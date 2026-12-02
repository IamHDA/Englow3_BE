package com.englow3.roadmap.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.roadmap.entity.RoadmapContentKind;
import com.englow3.roadmap.query.ItemProgressQuery;
import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;

/** D-EXAM-1 step 5d: an exam-part item is done once a submitted practice section covers the part. */
class ItemProgressQueryIntegrationTest extends PostgresIntegrationTest {

    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private ItemProgressQuery progress;

    private UUID learner;
    private UUID paper;
    private UUID writing1;
    private UUID writing2;
    private UUID speaking;

    private void setUpPaper() {
        learner = new LearnerFixture(jdbc).learner();
        ExamFixture exams = new ExamFixture(jdbc);
        paper = exams.publishedExam("IELTS progress " + learner, learner);
        UUID writing = exams.section(paper, 1, "WRITING");
        UUID speakingSection = exams.section(paper, 2, "SPEAKING");
        writing1 = exams.part(writing, 1, "Task 1");
        writing2 = exams.part(writing, 2, "Task 2");
        speaking = exams.part(speakingSection, 1, "Part 1");
    }

    private Map<UUID, Integer> read(UUID user) {
        return progress.percentDone(user, Map.of(RoadmapContentKind.EXAM_PART, List.of(writing1, writing2, speaking)));
    }

    @Test
    void aPartIsDoneOnceASubmittedPracticeSectionCoversIt() {
        setUpPaper();
        assertThat(read(learner)).as("nothing practised").isEmpty();

        practice(learner, "PRACTICE", List.of(writing1), "WRITING", "IN_PROGRESS");
        assertThat(read(learner)).as("an opened section is not handed in").isEmpty();

        practice(learner, "PRACTICE", List.of(writing1), "WRITING", "SUBMITTED");
        assertThat(read(learner)).containsOnlyKeys(writing1).containsEntry(writing1, 100);

        practice(learner, "PRACTICE", List.of(speaking), "SPEAKING", "SUBMITTED");
        assertThat(read(learner)).containsOnlyKeys(writing1, speaking);
    }

    @Test
    void onlyThePartsTheAttemptCoversCountAndOnlyForTheSameSkill() {
        setUpPaper();
        // Task 1 chosen, Writing section handed in: Task 2 was never covered.
        practice(learner, "PRACTICE", List.of(writing1), "WRITING", "SUBMITTED");
        // A submitted Speaking section does not make a Writing part done.
        practice(learner, "PRACTICE", List.of(writing2), "SPEAKING", "SUBMITTED");

        assertThat(read(learner)).containsOnlyKeys(writing1);
    }

    @Test
    void aFullAttemptOrSomebodyElsesPracticeDoesNotCount() {
        setUpPaper();
        UUID other = new LearnerFixture(jdbc).learner();
        practice(learner, "FULL", List.of(writing1), "WRITING", "SUBMITTED");
        practice(other, "PRACTICE", List.of(writing2), "WRITING", "SUBMITTED");

        assertThat(read(learner)).isEmpty();
        assertThat(read(other)).containsOnlyKeys(writing2);
    }

    /** A legacy item is never asked about; the other kinds beside it are still read. */
    @Test
    void aLegacyKindIsLeftOut() {
        setUpPaper();
        practice(learner, "PRACTICE", List.of(writing1), "WRITING", "SUBMITTED");

        var done = progress.percentDone(learner, Map.of(RoadmapContentKind.ASSESSMENT_TASK, List.of(UUID.randomUUID()),
                RoadmapContentKind.EXAM_PART, List.of(writing1)));

        assertThat(done).containsOnlyKeys(writing1);
    }

    private void practice(UUID user, String mode, List<UUID> parts, String sectionType, String sectionStatus) {
        UUID attempt = UUID.randomUUID();
        jdbc.sql("""
                insert into exam_attempts (id, exam_id, exam_version_number, user_id, status, started_at,
                                           expires_at, deadline_at, submitted_at, max_raw_score, question_count, mode)
                values (:id, :examId, 1, :userId, 'AWAITING_GRADES', now() - interval '1 hour',
                        now() + interval '1 day', now() + interval '1 day', now(), 9, 1, :mode)
                """).param("id", attempt).param("examId", paper).param("userId", user).param("mode", mode).update();
        parts.forEach(part -> jdbc
                .sql("insert into exam_attempt_parts (exam_attempt_id, section_part_id) values (:attempt, :part)")
                .param("attempt", attempt).param("part", part).update());
        boolean submitted = "SUBMITTED".equals(sectionStatus);
        jdbc.sql("""
                insert into attempt_section_results (id, exam_attempt_id, section_type, max_raw_score,
                                                     question_count, status, submitted_at, started_at, expires_at)
                values (:id, :attempt, :type, 9, 1, :status, :submittedAt, now() - interval '1 hour',
                        now() + interval '1 hour')
                """).param("id", UUID.randomUUID()).param("attempt", attempt).param("type", sectionType)
                .param("status", sectionStatus).param("submittedAt", submitted ? java.time.OffsetDateTime.now() : null)
                .update();
    }
}
