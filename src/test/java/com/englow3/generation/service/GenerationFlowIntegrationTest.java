package com.englow3.generation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import com.englow3.ai.api.AiJobHandler;
import com.englow3.ai.client.GenerationClient;
import com.englow3.generation.entity.GenerationKind;
import com.englow3.generation.entity.GenerationStatus;
import com.englow3.generation.worker.ContentGenerationHandler;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.support.SignedIn;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A generation request from the press of the button to a paper waiting for review, on the real schema and the real exam
 * writer. The AI service is a stand-in: each writing step returns a component, one of them wrong the first time;
 * assembling returns the pipeline-built four-section sample (src/test/resources/ielts/ai-sample-mock-test). The test
 * plays the worker: it runs each pending job and records it the way the worker does, in one transaction.
 */
class GenerationFlowIntegrationTest extends PostgresIntegrationTest {

    private static final String SET = "ielts/ai-sample-mock-test/";
    private static final String OLD_SET = "ielts/ai-sample-set/"; // Listening and Reading only: the shape before 4b

    @MockitoBean
    private GenerationClient client;

    @MockitoBean
    private ObjectStorageClient storage;

    @Autowired
    private GenerationService generation;

    @Autowired
    private GenerationArtifacts artifacts;

    @Autowired
    private ContentGenerationHandler handler;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JdbcClient jdbc;

    private UUID staff;
    private final List<JsonNode> stepBodies = new ArrayList<>();

    @BeforeEach
    void aStaffMemberAndAStandInAiService() throws Exception {
        staff = new LearnerFixture(jdbc).learner();
        jdbc.sql("update users set role = 'STAFF' where id = :id").param("id", staff).update();
        when(storage.presignGet(any(), any(), any())).thenReturn(java.net.URI.create("https://storage.test/x").toURL());

        when(client.step(anyString())).thenAnswer(call -> {
            JsonNode body = mapper.readTree((String) call.getArgument(0));
            stepBodies.add(body);
            String step = body.path("step").asString();
            ObjectNode reply = mapper.createObjectNode().put("topic", step);
            if (step.equals("plan")) {
                reply.put("title", "Rivers and cities");
            }
            ObjectNode out = mapper.createObjectNode().put("model", "stand-in");
            out.set("reply", reply);
            // Listening Part 1 is wrong the first time, so the problems go back to the model.
            boolean wrong = step.equals("listening-1") && !body.has("previous");
            out.set("problems", wrong ? mapper.valueToTree(List.of("Listening Part 1: give 2 speakers."))
                    : mapper.createArrayNode());
            return out.toString();
        });
        when(client.assemble(anyString())).thenAnswer(call -> {
            ObjectNode out = mapper.createObjectNode();
            out.set("paper", mapper.readTree(read(SET + "paper.json")));
            out.put("chart_png_base64", Base64.getEncoder().encodeToString(read(SET + "task1-chart.png")));
            ObjectNode listening = out.putObject("listening");
            for (int part = 1; part <= 4; part++) {
                listening.set(String.valueOf(part), mapper.valueToTree(List.of(
                        Map.of("speaker", "Anna", "text", "Part " + part + " opens.", "voice", "en-GB-SoniaNeural"))));
            }
            out.putArray("problems");
            return out.toString();
        });
        byte[] mp3 = { (byte) 0xFF, (byte) 0xF3, 0x44, (byte) 0xC4, 0, 0, 0, 0 };
        when(client.audio(anyString())).thenReturn(
                mapper.createObjectNode().put("mp3_base64", Base64.getEncoder().encodeToString(mp3)).toString());
    }

    @AfterEach
    void signOut() {
        SignedIn.out();
    }

    @Test
    void aRequestBecomesOneFourSectionPaperWaitingForReview() {
        SignedIn.as(jdbc, staff, "STAFF");
        var request = generation.request(GenerationKind.IELTS_FULL_TEST, "Rivers, please");
        assertThat(generation.allowance().remaining()).isEqualTo(2);
        SignedIn.out(); // the worker has no signed-in user

        int jobs = runAllJobs(request.id());

        var done = requestDetail(request.id());
        assertThat(done.status()).isEqualTo(GenerationStatus.COMPLETED);
        assertThat(done.title()).isEqualTo("Rivers and cities");
        assertThat(jobs).isEqualTo(19); // 18 steps, one of them twice

        // The wrong Listening Part 1 went back with its problems, and the brief reached every writing step.
        JsonNode retry = stepBodies.stream().filter(b -> b.path("step").asString().equals("listening-1"))
                .filter(b -> b.has("previous")).findFirst().orElseThrow();
        assertThat(retry.path("previous").path("problems").get(0).asString()).contains("give 2 speakers");
        assertThat(stepBodies).allSatisfy(b -> assertThat(b.path("brief").asString()).isEqualTo("Rivers, please"));

        assertThat(status("exams", done.examId())).isEqualTo("PENDING_REVIEW");
        assertThat(column("select created_by_user_id::text from exams where id = :id", done.examId()))
                .isEqualTo(staff.toString());
        assertThat(jdbc.sql("""
                select count(*) from section_parts p join exam_sections s on s.id = p.exam_section_id
                 where s.exam_id = :id and s.section_type = 'LISTENING' and p.audio_object_key like :prefix
                """).param("id", done.examId()).param("prefix", done.examId() + "/audios/%").query(Long.class).single())
                .isEqualTo(4);

        assertThat(chartKeys(done.examId())).hasSize(1)
                .allSatisfy(key -> assertThat(key).startsWith(done.examId() + "/images/"));
        assertThat(jdbc.sql("""
                select count(*) from question_sets qs join questions q on q.question_set_id = qs.id
                  join section_parts p on p.id = qs.section_part_id join exam_sections s on s.id = p.exam_section_id
                 where s.exam_id = :id and qs.image_object_key is not null and q.task_type = 'TASK_1'
                """).param("id", done.examId()).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("""
                select string_agg(section_type, ',' order by order_no) from exam_sections where exam_id = :id
                """).param("id", done.examId()).query(String.class).single())
                .isEqualTo("LISTENING,READING,WRITING,SPEAKING");
        assertThat(jdbc.sql("select count(*) from assessment_tasks where created_by_user_id = :u").param("u", staff)
                .query(Long.class).single()).as("no separate task drafts").isZero();
        assertThat(jdbc.sql("select count(*) from full_tests where created_by_user_id = :u").param("u", staff)
                .query(Long.class).single()).as("no full test").isZero();
    }

    @Test
    void threeRequestsADayCountOnlyThoseThatDidNotFail() {
        insertRequest("COMPLETED");
        insertRequest("FAILED");
        insertRequest("FAILED");
        insertRequest("COMPLETED");
        SignedIn.as(jdbc, staff, "STAFF");
        assertThat(generation.allowance().remaining()).isEqualTo(1);

        generation.request(GenerationKind.IELTS_FULL_TEST, null);

        jdbc.sql("update generation_requests set status = 'COMPLETED' where requested_by_user_id = :u")
                .param("u", staff).update();
        assertThatThrownBy(() -> generation.request(GenerationKind.IELTS_FULL_TEST, null))
                .isInstanceOf(ConflictException.class).hasMessageContaining("today's 3 requests");
    }

    @Test
    void aSecondRequestWaitsForTheFirstToFinish() {
        SignedIn.as(jdbc, staff, "STAFF");
        generation.request(GenerationKind.IELTS_FULL_TEST, null);

        assertThatThrownBy(() -> generation.request(GenerationKind.IELTS_FULL_TEST, null))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("GENERATION_IN_PROGRESS");
        assertThat(generation.allowance().inProgress()).isTrue();
    }

    /**
     * The case seen on testing: the chart step stopped (AI_JOB_EXPIRED) after the model had written every part.
     * Resuming picks the request up at the chart, asks the model for nothing it already wrote, and finishes the set
     * with one paper and one full test.
     */
    @Test
    void aFailedRequestResumesAtItsStepWithoutAskingTheModelAgain() {
        SignedIn.as(jdbc, staff, "STAFF");
        var request = generation.request(GenerationKind.IELTS_FULL_TEST, null);
        SignedIn.out();
        runUntil(request.id(), "chart");
        int writtenSteps = stepBodies.size();
        giveUpPendingJob(request.id(), "AI_JOB_EXPIRED");
        var failed = requestDetail(request.id());
        assertThat(failed.status()).isEqualTo(GenerationStatus.FAILED);
        assertThat(failed.step()).isEqualTo("chart");
        assertThat(failed.resumable()).isTrue();

        SignedIn.as(jdbc, staff, "STAFF");
        var resumed = generation.resume(request.id());
        SignedIn.out();
        assertThat(resumed.status()).isEqualTo(GenerationStatus.QUEUED);
        assertThat(resumed.step()).isEqualTo("chart");
        assertThat(resumed.resumeCount()).isEqualTo(1);
        assertThat(jdbc.sql("""
                select idempotency_key from ai_jobs where target_id = :r and status = 'PENDING'
                """).param("r", request.id()).query(String.class).single()).endsWith(":chart:0:resume-1");

        runAllJobs(request.id());

        var done = requestDetail(request.id());
        assertThat(done.status()).isEqualTo(GenerationStatus.COMPLETED);
        assertThat(stepBodies).as("no writing step was asked for again").hasSize(writtenSteps);
        assertThat(jdbc.sql("select count(*) from exams where created_by_user_id = :u").param("u", staff)
                .query(Long.class).single()).isEqualTo(1);
        assertThat(status("exams", done.examId())).isEqualTo("PENDING_REVIEW");
        assertThat(chartKeys(done.examId())).hasSize(1);
    }

    /**
     * A request assembled before the four-section paper holds a Listening and Reading draft and no Writing section. It
     * cannot take the chart, so it stops at the chart step with a stated reason instead of being retried or submitted.
     */
    @Test
    void aRequestAssembledInTheOldShapeStopsAtTheChartWithAClearCode() throws Exception {
        SignedIn.as(jdbc, staff, "STAFF");
        UUID id = generation.request(GenerationKind.IELTS_FULL_TEST, null).id();
        SignedIn.out();
        runUntil(id, "assemble");
        ObjectNode old = (ObjectNode) mapper.readTree(client.assemble("{}"));
        old.set("paper", mapper.readTree(read(OLD_SET + "paper.json")));
        artifacts.assemble(id, old.toString());
        String payload = jdbc.sql("""
                select input_payload::text from ai_jobs
                 where target_id = :r and status = 'PENDING' and input_payload::text like '%"chart"%'
                """).param("r", id).query(String.class).single();

        AiJobHandler.Outcome outcome = handler.run(UUID.randomUUID(), id, payload);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.retryable()).isFalse();
        assertThat(outcome.errorCode()).isEqualTo("GENERATED_PAPER_NO_TASK_1");
    }

    @Test
    void resumingFollowsTheAuthorsLimits() {
        SignedIn.as(jdbc, staff, "STAFF");
        var first = generation.request(GenerationKind.IELTS_FULL_TEST, null);
        SignedIn.out();
        giveUpPendingJob(first.id(), "AI_JOB_EXPIRED");

        SignedIn.as(jdbc, staff, "STAFF");
        generation.request(GenerationKind.IELTS_FULL_TEST, null);
        assertThatThrownBy(() -> generation.resume(first.id())).as("another request is running")
                .hasFieldOrPropertyWithValue("code", "GENERATION_IN_PROGRESS");

        jdbc.sql("update generation_requests set status = 'COMPLETED' where requested_by_user_id = :u and id <> :f")
                .param("u", staff).param("f", first.id()).update();
        insertRequest("COMPLETED");
        insertRequest("COMPLETED");
        assertThatThrownBy(() -> generation.resume(first.id())).as("today's three are used")
                .hasFieldOrPropertyWithValue("code", "GENERATION_DAILY_LIMIT");

        var finished = jdbc.sql(
                "select id from generation_requests where requested_by_user_id = :u and status = 'COMPLETED' limit 1")
                .param("u", staff).query(UUID.class).single();
        assertThatThrownBy(() -> generation.resume(finished)).hasFieldOrPropertyWithValue("code",
                "GENERATION_NOT_RESUMABLE");
    }

    /**
     * A request that failed on an earlier day used to skip the limit when resumed, and then counted on no day at all.
     * Resumed, it runs again today, so today's limit is asked and it counts today.
     */
    @Test
    void aFailedRequestOfAnEarlierDayCountsAgainstTodayOnceResumed() {
        SignedIn.as(jdbc, staff, "STAFF");
        var old = generation.request(GenerationKind.IELTS_FULL_TEST, null);
        SignedIn.out();
        giveUpPendingJob(old.id(), "AI_JOB_EXPIRED");
        jdbc.sql("""
                update generation_requests set created_at = created_at - interval '3 days',
                                               started_at = started_at - interval '3 days'
                 where id = :id
                """).param("id", old.id()).update();
        insertRequest("COMPLETED");
        insertRequest("COMPLETED");

        SignedIn.as(jdbc, staff, "STAFF");
        assertThat(generation.allowance().used()).isEqualTo(2);
        generation.resume(old.id());
        assertThat(generation.allowance().used()).as("the resumed request counts today").isEqualTo(3);
        SignedIn.out();

        jdbc.sql("update generation_requests set status = 'FAILED' where id = :id").param("id", old.id()).update();
        insertRequest("COMPLETED");
        SignedIn.as(jdbc, staff, "STAFF");
        assertThatThrownBy(() -> generation.resume(old.id())).as("today's three are used")
                .hasFieldOrPropertyWithValue("code", "GENERATION_DAILY_LIMIT");
    }

    /** What the worker does when the queue gives up on a step: the job fails and the request stops at it. */
    private void giveUpPendingJob(UUID requestId, String code) {
        var job = jdbc.sql("""
                select id, input_payload::text as payload from ai_jobs
                 where job_type = 'CONTENT_GENERATION' and status = 'PENDING' and target_id = :request
                """).param("request", requestId)
                .query((rs, n) -> new Object[] { rs.getObject("id", UUID.class), rs.getString("payload") }).single();
        jdbc.sql("update ai_jobs set status = 'FAILED', error_code = :code where id = :id").param("code", code)
                .param("id", job[0]).update();
        handler.onGaveUp(requestId, (String) job[1], code);
    }

    /** Plays the worker until no job of this request is pending. Returns how many it ran. */
    private int runAllJobs(UUID requestId) {
        return runUntil(requestId, null);
    }

    private int runUntil(UUID requestId, String stopBefore) {
        int ran = 0;
        while (true) {
            var job = jdbc.sql("""
                    select id, target_id, input_payload::text as payload from ai_jobs
                     where job_type = 'CONTENT_GENERATION' and status = 'PENDING' and target_id = :request
                     order by created_at limit 1
                    """).param("request", requestId).query((rs, n) -> new Object[] { rs.getObject("id", UUID.class),
                    rs.getObject("target_id", UUID.class), rs.getString("payload") }).optional();
            if (job.isEmpty()) {
                return ran;
            }
            UUID id = (UUID) job.get()[0];
            UUID target = (UUID) job.get()[1];
            String payload = (String) job.get()[2];
            if (stopBefore != null && payload.contains("\"" + stopBefore + "\"")) {
                return ran;
            }
            AiJobHandler.Outcome outcome = handler.run(id, target, payload);
            assertThat(outcome.success()).as("job %s: %s", payload, outcome.errorMessage()).isTrue();
            transactions.executeWithoutResult(tx -> {
                handler.complete(target, payload, outcome.outputPayload());
                jdbc.sql("update ai_jobs set status = 'COMPLETED' where id = :id").param("id", id).update();
            });
            ran++;
            assertThat(ran).as("runaway job loop").isLessThan(40);
        }
    }

    @Test
    void assemblyAndItsCheckpointSurviveLostJobAcknowledgementWithoutADuplicateDraft() throws Exception {
        SignedIn.as(jdbc, staff, "STAFF");
        UUID id = generation.request(GenerationKind.IELTS_FULL_TEST, null).id();
        SignedIn.out();
        runUntil(id, "assemble");
        String built = client.assemble("{}");
        artifacts.assemble(id, built);
        var first = requestDetail(id);
        artifacts.assemble(id, built);
        var repeated = requestDetail(id);
        handler.onGaveUp(id, "{\"step\":\"assemble\",\"attempt\":0}", "AI_JOB_STALLED");
        assertThat(requestDetail(id).status()).isEqualTo(GenerationStatus.RUNNING);
        assertThat(repeated.examId()).isEqualTo(first.examId());
        assertThat(jdbc.sql("select count(*) from exams where created_by_user_id=:u").param("u", staff)
                .query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from assessment_tasks where created_by_user_id=:u").param("u", staff)
                .query(Long.class).single()).isZero();
    }

    @Test
    void invalidAssemblyLeavesNoDraftAndCanBeRetried() throws Exception {
        SignedIn.as(jdbc, staff, "STAFF");
        UUID id = generation.request(GenerationKind.IELTS_FULL_TEST, null).id();
        SignedIn.out();
        runUntil(id, "assemble");
        String good = client.assemble("{}");
        var broken = mapper.readTree(good);
        ((ObjectNode) broken.path("paper").path("metadata")).put("title", "");
        assertThatThrownBy(() -> artifacts.assemble(id, broken.toString()))
                .isInstanceOf(com.englow3.shared.error.BadRequestException.class);
        assertThat(requestDetail(id).step()).isEqualTo("assemble");
        assertThat(jdbc.sql("select count(*) from exams where created_by_user_id=:u").param("u", staff)
                .query(Long.class).single()).isZero();
        artifacts.assemble(id, good);
        assertThat(requestDetail(id).examId()).isNotNull();
    }

    @Test
    void finishingSubmitsThePaperOnceAndRepeatsSafely() {
        SignedIn.as(jdbc, staff, "STAFF");
        UUID id = generation.request(GenerationKind.IELTS_FULL_TEST, null).id();
        SignedIn.out();
        runUntil(id, "finish");
        var pending = requestDetail(id);
        jdbc.sql("update exams set status='PENDING_REVIEW' where id=:id").param("id", pending.examId()).update();
        assertThatThrownBy(() -> artifacts.finish(id)).isInstanceOf(ConflictException.class);
        assertThat(requestDetail(id).step()).as("a refused submission leaves the request at finish")
                .isEqualTo("finish");
        jdbc.sql("update exams set status='DRAFT' where id=:id").param("id", pending.examId()).update();

        artifacts.finish(id);
        artifacts.finish(id);

        assertThat(requestDetail(id).status()).isEqualTo(GenerationStatus.COMPLETED);
        assertThat(status("exams", pending.examId())).isEqualTo("PENDING_REVIEW");
    }

    private List<String> chartKeys(UUID examId) {
        return jdbc.sql("""
                select qs.image_object_key from question_sets qs join section_parts p on p.id = qs.section_part_id
                  join exam_sections s on s.id = p.exam_section_id
                 where s.exam_id = :id and qs.image_object_key is not null
                """).param("id", examId).query(String.class).list();
    }

    private com.englow3.generation.dto.result.GenerationRequestResult requestDetail(UUID id) {
        var previous = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        try {
            SignedIn.as(jdbc, staff, "STAFF");
            return generation.detail(id);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(previous);
        }
    }

    private void insertRequest(String status) {
        jdbc.sql("""
                insert into generation_requests (id, kind, requested_by_user_id, status, step, created_at, updated_at,
                                                 started_at)
                values (:id, 'IELTS_FULL_TEST', :u, :status, 'plan', :now, :now, :now)
                """).param("id", UUID.randomUUID()).param("u", staff).param("status", status)
                .param("now", java.sql.Timestamp.from(Instant.now())).update();
    }

    private String status(String table, UUID id) {
        return column("select status from " + table + " where id = :id", id);
    }

    private String column(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(String.class).single();
    }

    private static byte[] read(String path) throws IOException {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return in.readAllBytes();
        }
    }
}
