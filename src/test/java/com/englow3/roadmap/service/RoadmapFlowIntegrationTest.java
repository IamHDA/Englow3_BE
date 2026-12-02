package com.englow3.roadmap.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.ai.api.AiJobHandler.Outcome;
import com.englow3.ai.client.LlmClient;
import com.englow3.roadmap.dto.result.RoadmapResult;
import com.englow3.roadmap.entity.RoadmapContentKind;
import com.englow3.exam.api.ExamSittingScored;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.service.ExamAttemptService;
import com.englow3.roadmap.api.RoadmapTodayReader;
import com.englow3.roadmap.worker.RoadmapGenerationHandler;
import com.englow3.shared.time.StudyCalendar;
import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.support.SignedIn;
import tools.jackson.databind.ObjectMapper;

/**
 * A roadmap from the request to the finish, against the real schema: the plan goes out as a queued job with everything
 * the generator needs, a plan that keeps the rules is written, progress comes from activity, and the milestone - a mock
 * paper or the level check - moves the plan on. The model is the one thing stubbed.
 */
class RoadmapFlowIntegrationTest extends PostgresIntegrationTest {

    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private RoadmapService roadmapService;
    @Autowired
    private LevelCheckService levelCheckService;
    @Autowired
    private ExamAttemptService attempts;
    @Autowired
    private RoadmapPlanWriter writer;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private StudyCalendar calendar;
    @Autowired
    private RoadmapTodayReader todayReader;
    @Autowired
    private RoadmapResultSync sync;
    @Autowired
    private org.springframework.context.ApplicationEventPublisher events;

    private final LlmClient llm = mock(LlmClient.class);
    private RoadmapGenerationHandler handler;
    private LearnerFixture fixture;
    private UUID learner;
    private UUID quiz;

    @BeforeEach
    void setUp() {
        handler = new RoadmapGenerationHandler(llm, writer, mapper);
        fixture = new LearnerFixture(jdbc);
        learner = fixture.learner();
        quiz = fixture.publishedQuiz("Thì hiện tại đơn " + learner, learner);
        jdbc.sql("update quizzes set target_level = 'A2' where id = :id").param("id", quiz).update();
        SignedIn.as(jdbc, learner);
        jdbc.sql(
                """
                        insert into score_conversions(certificate_type,section_type,raw_score_from,raw_score_to,converted_score,effective_from,source_reference)
                        values ('TOEIC','LISTENING',0,99,5,'2000-01-01','Integration fixture only'),
                               ('TOEIC','LISTENING',100,100,495,'2000-01-01','Integration fixture only'),
                               ('TOEIC','READING',0,99,5,'2000-01-01','Integration fixture only'),
                               ('TOEIC','READING',100,100,495,'2000-01-01','Integration fixture only')
                        on conflict do nothing
                        """)
                .update();
    }

    @AfterEach
    void signOut() {
        SignedIn.out();
    }

    @Test
    void aLevelGoalIsPlannedThenClosedByTheLevelCheck() throws Exception {
        profile("A2", null, null, "B1");

        RoadmapResult requested = roadmapService.create();
        assertThat(requested.status()).hasToString("GENERATING");
        assertThat(roadmapService.create().id()).as("asking again for the same goal is the same plan")
                .isEqualTo(requested.id());

        LocalDate today = calendar.today();
        answerWith("""
                {"stages": [{"title": "Lên B1", "fromLevel": "A2", "toLevel": "B1",
                  "plannedStart": "%s", "plannedEnd": "%s",
                  "items": [{"kind": "QUIZ", "contentId": "%s", "plannedWeek": 1, "targetPercent": 80}],
                  "milestone": {}}]}
                """.formatted(today, today.plusWeeks(6), quiz));
        runJob(requested.id());

        RoadmapResult active = roadmapService.current().orElseThrow();
        assertThat(active.status()).hasToString("ACTIVE");
        RoadmapResult.Stage stage = active.stages().getFirst();
        assertThat(stage.status()).hasToString("CURRENT");
        assertThat(stage.items()).singleElement().satisfies(item -> assertThat(item.done()).isFalse());
        assertThat(stage.milestone().kind()).hasToString("LEVEL_CHECK");
        assertThat(stage.milestone().ready()).isFalse();

        var todayBefore = todayReader.today(learner).orElseThrow();
        assertThat(todayBefore.items()).extracting(RoadmapTodayReader.TodayItem::contentId).containsExactly(quiz);
        assertThat(todayBefore.milestone()).as("not before the required work is done").isNull();

        fixture.quizAttempt(learner, quiz, 90, true, Instant.now());
        assertThat(roadmapService.current().orElseThrow().stages().getFirst().milestone().ready()).isTrue();
        var todayAfter = todayReader.today(learner).orElseThrow();
        assertThat(todayAfter.items()).isEmpty();
        assertThat(todayAfter.milestone().milestoneId()).isEqualTo(stage.milestone().id());

        UUID paper = levelCheckPaper();
        var started = levelCheckService.start();
        assertThat(started.examId()).isEqualTo(paper);
        assertThat(started.resumed()).isFalse();
        var again = levelCheckService.start();
        assertThat(again.examAttemptId()).as("the open attempt is returned, not a second one")
                .isEqualTo(started.examAttemptId());
        assertThat(again.resumed()).isTrue();
        assertThat(levelCheckService.latest().orElseThrow().status()).isEqualTo("IN_PROGRESS");

        // The paper has no Speaking section, so the written parts make the whole. Reading 2/2 is C2 and listening
        // 1/2 is B1: (6x40 + 3x30) / 70 = 4.7, rounded down to B2. Submitting scores it, and the exam module's
        // announcement records the level and closes the stage with nobody on the page.
        attempts.submit(new SubmitExamAttemptCommand(started.examAttemptId(), rightAnswers(paper, 2, 1)));

        assertThat(jdbc.sql("select status from learning_roadmaps where id = :id").param("id", requested.id())
                .query(String.class).single()).isEqualTo("COMPLETED");
        var done = levelCheckService.latest().orElseThrow();
        assertThat(done.examAttemptId()).isEqualTo(started.examAttemptId());
        assertThat(done.status()).isEqualTo("SCORED");
        assertThat(done.vocabLevel()).hasToString("C2");
        assertThat(done.listeningLevel()).hasToString("B1");
        assertThat(done.resultLevel()).hasToString("B2");
        assertThat(jdbc.sql("select result_exam_attempt_id from roadmap_milestones where id = :id")
                .param("id", stage.milestone().id()).query(UUID.class).single()).isEqualTo(started.examAttemptId());
        assertThat(jdbc.sql("select level_check_id from learner_profiles where user_id = :id").param("id", learner)
                .query(UUID.class).single()).isEqualTo(started.examAttemptId());
        // The sweep offers the same attempt again; nothing is applied twice.
        sync.refreshLevelCheck(learner, started.examAttemptId());
        assertThat(jdbc.sql("select attempt_count from roadmap_milestones where id = :id")
                .param("id", stage.milestone().id()).query(Integer.class).single()).isEqualTo(1);

        RoadmapResult finished = roadmapService.current().orElseThrow();
        assertThat(finished.status()).hasToString("COMPLETED");
        assertThat(todayReader.today(learner)).as("a finished roadmap leaves the daily path to its own rules")
                .isEmpty();
        assertThat(finished.stages().getFirst().status()).hasToString("PASSED");
        assertThat(finished.stages().getFirst().milestone().resultLevel()).hasToString("B2");
        assertThat(jdbc.sql("select current_level from learner_profiles where user_id = :id").param("id", learner)
                .query(String.class).single()).isEqualTo("B2");
    }

    @Test
    void aPlanThatBreaksTheRulesIsAskedForAgainAndNeverWritten() throws Exception {
        profile("A2", null, null, "B1");
        RoadmapResult requested = roadmapService.create();
        answerWith("""
                {"stages": [{"fromLevel": "A2", "toLevel": "B1", "plannedStart": "%s", "plannedEnd": "%s",
                  "items": [{"kind": "QUIZ", "contentId": "%s", "plannedWeek": 1}], "milestone": {}}]}
                """.formatted(calendar.today(), calendar.today().plusWeeks(4), UUID.randomUUID()));

        Outcome outcome = handler.run(UUID.randomUUID(), requested.id(), payload(requested.id()));

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.retryable()).isTrue();
        assertThat(outcome.errorCode()).isEqualTo("ROADMAP_PLAN_INVALID");
        handler.onGaveUp(requested.id(), outcome.errorCode());
        assertThat(roadmapService.current().orElseThrow().status()).hasToString("FAILED");
        assertThat(roadmapService.create().status()).as("a failed plan can be asked for again")
                .hasToString("GENERATING");
    }

    @Test
    void aFailedMockAsksForAReplanAndAPassMovesToTheNextStage() throws Exception {
        profile("B1", "TOEIC", new BigDecimal("650"), null);
        purpose("CERTIFICATE");
        UUID mock = new ExamFixture(jdbc).publishedExam("TOEIC mock " + learner, learner);
        jdbc.sql("update exams set certificate_type = 'TOEIC' where id = :id").param("id", mock).update();
        RoadmapResult requested = roadmapService.create();
        LocalDate today = calendar.today();
        answerWith("""
                {"stages": [
                  {"fromLevel": "B1", "toLevel": "B2", "plannedStart": "%s", "plannedEnd": "%s",
                   "items": [{"kind": "QUIZ", "contentId": "%s", "plannedWeek": 1}],
                   "milestone": {"examId": "%s", "requiredScore": 550}},
                  {"fromLevel": "B2", "toLevel": "B2", "plannedStart": "%s", "plannedEnd": "%s",
                   "items": [{"kind": "QUIZ", "contentId": "%s", "plannedWeek": 1}],
                   "milestone": {"examId": "%s", "requiredScore": 650}}]}
                """.formatted(today, today.plusWeeks(4), quiz, mock, today.plusWeeks(4).plusDays(1),
                today.plusWeeks(10), quiz, mock));
        runJob(requested.id());
        UUID milestone = roadmapService.current().orElseThrow().stages().getFirst().milestone().id();

        RoadmapResult afterFail = roadmapService.recordMockSitting(milestone, mockSitting(mock, "500"));
        assertThat(afterFail.stages().getFirst().milestone().status()).hasToString("FAILED");
        assertThat(afterFail.adjusting()).isTrue();
        assertThat(afterFail.pendingReason()).hasToString("MILESTONE_FAILED");

        UUID passing = mockSitting(mock, "600");
        // Practising a few parts of the paper is no milestone.
        events.publishEvent(new ExamSittingScored(passing, learner, mock, false));
        assertThat(stageStatuses(requested.id())).containsExactly("CURRENT", "LOCKED");
        // The sweep finds the full sitting even if its announcement was lost.
        sync.refreshRoadmap(requested.id());
        assertThat(stageStatuses(requested.id())).containsExactly("PASSED", "CURRENT");
        RoadmapResult afterPass = roadmapService.current().orElseThrow();
        assertThat(afterPass.adjusting()).as("a pass makes the replan moot").isFalse();
        assertThat(afterPass.stages().get(1).milestone().status())
                .as("the sitting that closed stage 1 does not count again for stage 2's mock on the same paper")
                .hasToString("PENDING");
        assertThat(afterPass.stages()).extracting(stage -> stage.status().name()).containsExactly("PASSED", "CURRENT");
        assertThatThrownBy(() -> roadmapService.recordMockSitting(afterPass.stages().get(1).milestone().id(), passing))
                .isInstanceOf(com.englow3.shared.error.DomainException.class);
        assertThat(afterPass.adjustments()).extracting(adjustment -> adjustment.reason().name())
                .contains("MILESTONE_PASSED");
        assertThatThrownBy(() -> roadmapService.recordMockSitting(milestone, mockSitting(mock, "700")))
                .hasFieldOrPropertyWithValue("code", "MILESTONE_NOT_CURRENT");
    }

    /** An IELTS goal is planned on four-section papers and passed on the overall band of a scored attempt. */
    @Test
    void anIeltsGoalIsPlannedOnAFourSectionPaperAndPassedOnItsOverallBand() throws Exception {
        profile("B1", "IELTS", new BigDecimal("6.5"), null);
        purpose("CERTIFICATE");
        UUID paper = ieltsPaper("IELTS full paper ", "READING", "LISTENING", "WRITING", "SPEAKING");
        UUID readingListeningOnly = ieltsPaper("IELTS L/R ", "READING", "LISTENING");
        RoadmapResult requested = roadmapService.create();
        assertThat(payload(requested.id())).contains(paper.toString()).doesNotContain(readingListeningOnly.toString());
        LocalDate today = calendar.today();
        answerWith("""
                {"stages": [{"fromLevel": "B1", "toLevel": "B2", "plannedStart": "%s", "plannedEnd": "%s",
                   "items": [{"kind": "QUIZ", "contentId": "%s", "plannedWeek": 1}],
                   "milestone": {"examId": "%s", "requiredScore": 6.5}}]}
                """.formatted(today, today.plusWeeks(4), quiz, paper));
        runJob(requested.id());
        var milestone = roadmapService.current().orElseThrow().stages().getFirst().milestone();
        assertThat(milestone.examId()).isEqualTo(paper);

        sync.examSittingScored(learner, mockSitting(paper, "6.0"));
        assertThat(milestoneStatus(milestone.id())).as("band 6.0 is below 6.5").isEqualTo("FAILED");

        sync.examSittingScored(learner, mockSitting(paper, "7.0"));
        assertThat(milestoneStatus(milestone.id())).isEqualTo("PASSED");
        assertThat(jdbc.sql("select result_score from roadmap_milestones where id = :id").param("id", milestone.id())
                .query(BigDecimal.class).single()).isEqualByComparingTo("7.0");
        assertThat(roadmapService.current().orElseThrow().status()).hasToString("COMPLETED");
    }

    /**
     * D-EXAM-1 step 5d: an IELTS roadmap schedules Writing/Speaking parts of the paper (not assessment tasks), shows
     * them with their paper, and counts one done once a submitted practice section covers it.
     */
    @Test
    void anIeltsRoadmapSchedulesWritingAndSpeakingPartsAndTheyCompleteOnASubmittedPractice() throws Exception {
        profile("B1", "IELTS", new BigDecimal("6.5"), null);
        purpose("CERTIFICATE");
        UUID paper = ieltsPaper("IELTS ws paper ", "READING", "LISTENING");
        ExamFixture exams = new ExamFixture(jdbc);
        UUID writing = exams.section(paper, 3, "WRITING");
        UUID speakingSection = exams.section(paper, 4, "SPEAKING");
        UUID task1 = exams.part(writing, 1, "Task 1");
        exams.responseQuestion(exams.questionSet(task1, 1), 1, "WRITTEN_RESPONSE", "TASK_1");
        UUID speaking = exams.part(speakingSection, 1, "Part 1");
        exams.responseQuestion(exams.questionSet(speaking, 1), 1, "SPOKEN_RESPONSE", "PART_1");
        RoadmapResult requested = roadmapService.create();
        assertThat(payload(requested.id())).contains(task1.toString(), speaking.toString()).contains("EXAM_PART");

        LocalDate today = calendar.today();
        answerWith("""
                {"stages": [{"fromLevel": "B1", "toLevel": "B2", "plannedStart": "%s", "plannedEnd": "%s",
                   "items": [{"kind": "EXAM_PART", "contentId": "%s", "plannedWeek": 1, "targetPercent": 100},
                             {"kind": "EXAM_PART", "contentId": "%s", "plannedWeek": 1, "targetPercent": 100}],
                   "milestone": {"examId": "%s", "requiredScore": 6.5}}]}
                """.formatted(today, today.plusWeeks(4), task1, speaking, paper));
        runJob(requested.id());

        var items = roadmapService.current().orElseThrow().stages().getFirst().items();
        assertThat(items).extracting(RoadmapResult.Item::kind).containsOnly(RoadmapContentKind.EXAM_PART);
        assertThat(items).extracting(RoadmapResult.Item::examId).containsOnly(paper);
        assertThat(items).extracting(RoadmapResult.Item::done).containsOnly(false);
        assertThat(items.getFirst().title()).endsWith(" - Task 1");
        var todayItems = todayReader.today(learner).orElseThrow().items();
        assertThat(todayItems).extracting(RoadmapTodayReader.TodayItem::examId).containsOnly(paper);
        assertThat(todayItems).extracting(RoadmapTodayReader.TodayItem::contentId).containsExactly(task1, speaking);

        UUID attempt = UUID.randomUUID();
        jdbc.sql("""
                insert into exam_attempts (id, exam_id, exam_version_number, user_id, status, started_at, expires_at,
                                           deadline_at, submitted_at, max_raw_score, question_count, mode)
                values (:id, :exam, 1, :user, 'AWAITING_GRADES', now() - interval '1 hour', now() + interval '1 day',
                        now() + interval '1 day', now(), 9, 1, 'PRACTICE')
                """).param("id", attempt).param("exam", paper).param("user", learner).update();
        jdbc.sql("insert into exam_attempt_parts (exam_attempt_id, section_part_id) values (:attempt, :part)")
                .param("attempt", attempt).param("part", task1).update();
        jdbc.sql("""
                insert into attempt_section_results (id, exam_attempt_id, section_type, max_raw_score, question_count,
                                                     status, submitted_at, started_at, expires_at)
                values (gen_random_uuid(), :attempt, 'WRITING', 9, 1, 'SUBMITTED', now(), now() - interval '1 hour',
                        now() + interval '1 hour')
                """).param("attempt", attempt).update();

        var after = roadmapService.current().orElseThrow().stages().getFirst().items();
        assertThat(after).filteredOn(item -> item.contentId().equals(task1)).singleElement()
                .satisfies(item -> assertThat(item.done()).isTrue());
        assertThat(after).filteredOn(item -> item.contentId().equals(speaking)).singleElement()
                .satisfies(item -> assertThat(item.percentDone()).isZero());
        assertThat(todayReader.today(learner).orElseThrow().items()).extracting(RoadmapTodayReader.TodayItem::contentId)
                .containsExactly(speaking);
    }

    /** A learner whose goal is not IELTS is offered no Writing or Speaking. */
    @Test
    void aLevelGoalLearnerIsOfferedNoExamParts() {
        profile("A2", null, null, "B1");
        UUID paper = ieltsPaper("IELTS ws other ", "READING");
        ExamFixture exams = new ExamFixture(jdbc);
        UUID part = exams.part(exams.section(paper, 2, "WRITING"), 1, "Task 1");
        exams.responseQuestion(exams.questionSet(part, 1), 1, "WRITTEN_RESPONSE", "TASK_1");

        RoadmapResult requested = roadmapService.create();

        assertThat(payload(requested.id())).doesNotContain(part.toString()).doesNotContain("EXAM_PART");
    }

    /**
     * Rows from before step 5d may still hold ASSESSMENT_TASK items. They are read, summed up, swept and put on the
     * daily path without failing, and count for nothing: not required of the learner, not listed.
     */
    @Test
    void legacyAssessmentTaskItemsAreSkippedEverywhere() {
        profile("B1", "IELTS", new BigDecimal("6.5"), null);
        UUID roadmap = UUID.randomUUID();
        UUID stage = UUID.randomUUID();
        UUID legacy = UUID.randomUUID();
        jdbc.sql("""
                insert into learning_roadmaps (id, user_id, status, goal_type, target_certificate, target_score,
                                               start_level)
                values (:id, :user, 'ACTIVE', 'CERTIFICATE', 'IELTS', 6.5, 'B1')
                """).param("id", roadmap).param("user", learner).update();
        jdbc.sql("""
                insert into roadmap_stages (id, roadmap_id, order_no, title, from_level, to_level, planned_start,
                                            planned_end, status, created_at)
                values (:id, :roadmap, 1, 'Stage 1', 'B1', 'B2', current_date, current_date + 30, 'CURRENT',
                        now() - interval '1 hour')
                """).param("id", stage).param("roadmap", roadmap).update();
        jdbc.sql("""
                insert into roadmap_items (id, stage_id, order_no, content_kind, content_id, title, skill, required,
                                           target_percent, planned_week, estimated_minutes)
                values (gen_random_uuid(), :stage, 1, 'ASSESSMENT_TASK', :task, 'Bài viết cũ', 'WRITING', true, 100,
                        1, 30),
                       (gen_random_uuid(), :stage, 2, 'QUIZ', :quiz, 'Thì hiện tại', 'GRAMMAR', true, 80, 1, 15)
                """).param("stage", stage).param("task", legacy).param("quiz", quiz).update();

        var stageRead = roadmapService.current().orElseThrow().stages().getFirst();
        var today = todayReader.today(learner).orElseThrow();
        sync.refreshRoadmap(roadmap);

        assertThat(stageRead.items()).extracting(RoadmapResult.Item::contentId).containsExactly(quiz);
        assertThat(today.items()).extracting(RoadmapTodayReader.TodayItem::contentId).containsExactly(quiz);
        assertThat(stageStatuses(roadmap)).containsExactly("CURRENT");
        fixture.quizAttempt(learner, quiz, 90, true, Instant.now());
        assertThat(roadmapService.current().orElseThrow().stages().getFirst().percentDone()).isEqualTo(100);
        assertThat(todayReader.today(learner).orElseThrow().items()).isEmpty();
    }

    /** A row from before D-EXAM-1 names a full test and no paper: it is read and swept without failing, and stays. */
    @Test
    void aMilestoneThatNamesAFullTestIsReadAndSweptWithoutFailing() {
        profile("B1", "IELTS", new BigDecimal("6.5"), null);
        UUID roadmap = UUID.randomUUID();
        UUID stage = UUID.randomUUID();
        UUID milestone = UUID.randomUUID();
        jdbc.sql("""
                insert into learning_roadmaps (id, user_id, status, goal_type, target_certificate, target_score,
                                               start_level)
                values (:id, :user, 'ACTIVE', 'CERTIFICATE', 'IELTS', 6.5, 'B1')
                """).param("id", roadmap).param("user", learner).update();
        jdbc.sql("""
                insert into roadmap_stages (id, roadmap_id, order_no, title, from_level, to_level, planned_start,
                                            planned_end, status, created_at)
                values (:id, :roadmap, 1, 'Stage 1', 'B1', 'B2', current_date, current_date + 30, 'CURRENT',
                        now() - interval '1 hour')
                """).param("id", stage).param("roadmap", roadmap).update();
        jdbc.sql("""
                insert into roadmap_milestones (id, stage_id, kind, full_test_id, required_score, status)
                values (:id, :stage, 'CERTIFICATE_MOCK', gen_random_uuid(), 6.5, 'PENDING')
                """).param("id", milestone).param("stage", stage).update();

        var read = roadmapService.current().orElseThrow().stages().getFirst().milestone();
        sync.examSittingScored(learner, UUID.randomUUID());
        sync.refreshRoadmap(roadmap);

        assertThat(read.examId()).isNull();
        assertThat(milestoneStatus(milestone)).isEqualTo("PENDING");
        assertThat(stageStatuses(roadmap)).containsExactly("CURRENT");
    }

    @Test
    void aDifferentGoalSupersedesThePlanAndAbandoningEndsIt() {
        profile("A2", null, null, "B1");
        RoadmapResult first = roadmapService.create();
        purpose("CERTIFICATE");
        // TOEIC: its mock papers need no four-section paper to plan from.
        jdbc.sql("update learner_profiles set target_level = null, target_certificate_type = 'TOEIC', "
                + "target_score = 650 where user_id = :id").param("id", learner).update();
        UUID mock = new ExamFixture(jdbc).publishedExam("TOEIC mock " + learner, learner);
        jdbc.sql("update exams set certificate_type = 'TOEIC' where id = :id").param("id", mock).update();

        RoadmapResult second = roadmapService.create();

        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(jdbc.sql("select status from learning_roadmaps where id = :id").param("id", first.id())
                .query(String.class).single()).isEqualTo("SUPERSEDED");
        roadmapService.abandon();
        assertThat(roadmapService.current().orElseThrow().status()).hasToString("ABANDONED");
    }

    private void profile(String current, String certificate, BigDecimal targetScore, String targetLevel) {
        jdbc.sql("""
                insert into learner_profiles (id, user_id, current_level, target_certificate_type, target_score,
                                              target_level, target_date, daily_study_minutes)
                values (:id, :user, :current, :certificate, :score, :level, :date, 60)
                """).param("id", UUID.randomUUID()).param("user", learner).param("current", current)
                .param("certificate", certificate).param("score", targetScore).param("level", targetLevel)
                .param("date", calendar.today().plusMonths(8)).update();
    }

    /** A published IELTS mock, the newest, with one empty section of each given type. */
    private UUID ieltsPaper(String title, String... sectionTypes) {
        ExamFixture exams = new ExamFixture(jdbc);
        UUID paper = exams.publishedExam(title + learner, learner);
        jdbc.sql("update exams set certificate_type = 'IELTS', published_at = now() where id = :id").param("id", paper)
                .update();
        for (int i = 0; i < sectionTypes.length; i++) {
            exams.section(paper, i + 1, sectionTypes[i]);
        }
        return paper;
    }

    private String milestoneStatus(UUID milestone) {
        return jdbc.sql("select status from roadmap_milestones where id = :id").param("id", milestone)
                .query(String.class).single();
    }

    private java.util.List<String> stageStatuses(UUID roadmapId) {
        return jdbc.sql("select status from roadmap_stages where roadmap_id = :id and status <> 'REPLACED' "
                + "order by order_no").param("id", roadmapId).query(String.class).list();
    }

    private void purpose(String code) {
        jdbc.sql("""
                insert into user_learning_purposes (user_id, learning_purpose_id)
                select :user, id from learning_purposes where purpose_code = :code
                """).param("user", learner).param("code", code).update();
    }

    private void answerWith(String plan) throws Exception {
        String raw = mapper.writeValueAsString(java.util.Map.of("content", plan, "model", "stub-model"));
        when(llm.generateStructured(anyString(), anyString(), anyInt())).thenReturn(raw);
    }

    private String payload(UUID roadmapId) {
        return jdbc.sql("""
                select input_payload from ai_jobs where target_id = :id and job_type = 'ROADMAP_GENERATION'
                 order by created_at desc limit 1
                """).param("id", roadmapId).query(String.class).single();
    }

    /** What the worker does: run outside a transaction, then complete under the claim. */
    private void runJob(UUID roadmapId) {
        String payload = payload(roadmapId);
        Outcome outcome = handler.run(UUID.randomUUID(), roadmapId, payload);
        assertThat(outcome.success()).as(outcome.errorMessage()).isTrue();
        handler.complete(roadmapId, payload, outcome.outputPayload());
    }

    private UUID levelCheckPaper() {
        ExamFixture exams = new ExamFixture(jdbc);
        UUID paper = exams.publishedExam("Level check " + learner, learner);
        jdbc.sql("update exams set exam_type = 'LEVEL_CHECK', published_at = now() where id = :id").param("id", paper)
                .update();
        UUID reading = exams.questionSet(exams.part(exams.section(paper, 1, "READING"), 1, "Grammar"), 1);
        UUID listening = exams.questionSet(exams.part(exams.section(paper, 2, "LISTENING"), 1, "Listening"), 1);
        for (UUID question : List.of(exams.question(reading, 1, "r1"), exams.question(reading, 2, "r2"),
                exams.question(listening, 1, "l1"), exams.question(listening, 2, "l2"))) {
            exams.option(question, 1, "Right", true);
            exams.option(question, 2, "Wrong", false);
        }
        return paper;
    }

    /**
     * The first {@code readingRight} reading and {@code listeningRight} listening questions answered with their right
     * option, the others with the wrong one.
     */
    private List<SubmittedAnswer> rightAnswers(UUID paper, int readingRight, int listeningRight) {
        return jdbc.sql("""
                select q.id as question_id, es.section_type, q.order_no,
                       (select o.id from question_options o where o.question_id = q.id and o.is_correct) as right_id,
                       (select o.id from question_options o where o.question_id = q.id and not o.is_correct) as wrong_id
                  from questions q
                  join question_sets qs on qs.id = q.question_set_id
                  join section_parts sp on sp.id = qs.section_part_id
                  join exam_sections es on es.id = sp.exam_section_id
                 where es.exam_id = :paper
                """).param("paper", paper).query((rs, row) -> {
            int limit = "READING".equals(rs.getString("section_type")) ? readingRight : listeningRight;
            UUID option = rs.getInt("order_no") <= limit ? rs.getObject("right_id", UUID.class)
                    : rs.getObject("wrong_id", UUID.class);
            return new SubmittedAnswer(rs.getObject("question_id", UUID.class), List.of(option));
        }).list();
    }

    private UUID mockSitting(UUID paper, String band) {
        return insertAttempt(paper, new BigDecimal(band));
    }

    private UUID insertAttempt(UUID exam, BigDecimal converted) {
        UUID id = UUID.randomUUID();
        Instant started = Instant.now();
        jdbc.sql("""
                insert into exam_attempts (id, exam_id, exam_version_number, user_id, status, started_at, expires_at,
                                           max_raw_score, question_count, score_percentage, converted_score, mode,
                                           scored_at)
                values (:id, :exam, 1, :user, 'SCORED', :started, :expires, 4, 4, 75, :converted,
                        'FULL', :started)
                """).param("id", id).param("exam", exam).param("user", learner).param("converted", converted)
                .param("started", java.sql.Timestamp.from(started))
                .param("expires", java.sql.Timestamp.from(started.plusSeconds(3600))).update();
        return id;
    }
}
