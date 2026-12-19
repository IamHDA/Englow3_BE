package com.englow3.user.service;

import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.englow3.support.*;
import com.englow3.user.api.PlacementRecorder;
import com.englow3.user.entity.Role;
import com.englow3.exam.service.*;
import com.englow3.exam.dto.command.*;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.SectionType;
import com.englow3.dictation.service.AdminDictationService;
import com.englow3.dictation.entity.DictationLessonStatus;
import com.englow3.shared.error.*;

@Transactional
class ProductionJourneysIntegrationTest extends PostgresIntegrationTest {
    @Autowired
    JdbcClient jdbc;
    @Autowired
    AdminUserService userAdmin;
    @Autowired
    AdminDictationService lessons;
    @Autowired
    ScoreConfigurationService conversions;
    @Autowired
    ExamAttemptService exams;
    @Autowired
    ExamAttemptScoringService attemptScoring;
    @Autowired
    PlacementRecorder placements;
    @Autowired
    AccountService accounts;
    @Autowired
    WebApplicationContext web;
    LearnerFixture fixture;

    @BeforeEach
    void setup() {
        fixture = new LearnerFixture(jdbc);
    }

    @AfterEach
    void signOut() {
        SignedIn.out();
    }

    UUID person(String role) {
        UUID id = fixture.learner();
        jdbc.sql("update users set role=:role where id=:id").param("role", role).param("id", id).update();
        return id;
    }

    @Test
    void roleChangesRejectStaleUpdatesAndSelfDemotion() {
        UUID admin = person("ADMIN"), learner = person("LEARNER");
        SignedIn.as(jdbc, admin, "ADMIN");
        assertThat(userAdmin.changeRole(learner, Role.LEARNER, Role.STAFF).role()).isEqualTo(Role.STAFF);
        assertThatThrownBy(() -> userAdmin.changeRole(learner, Role.LEARNER, Role.ADMIN))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> userAdmin.changeRole(admin, Role.ADMIN, Role.LEARNER))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void privateDraftsAreScopedInListsAndCannotBeReadByOtherStaff() {
        UUID first = person("STAFF"), second = person("STAFF");
        UUID lesson = fixture.publishedDictationLesson("Private lesson " + first, first);
        jdbc.sql("update dictation_lessons set status='DRAFT', published_at=null where id=:id").param("id", lesson)
                .update();
        SignedIn.as(jdbc, second, "STAFF");
        assertThatThrownBy(() -> lessons.authoringDetail(lesson)).isInstanceOf(ForbiddenException.class);
        assertThat(lessons.searchForAuthoring(DictationLessonStatus.DRAFT, "Private lesson " + first,
                PageRequest.of(0, 20))).isEmpty();
        SignedIn.as(jdbc, first, "STAFF");
        assertThat(lessons.authoringDetail(lesson).id()).isEqualTo(lesson);
        SignedIn.as(jdbc, second, "ADMIN");
        assertThat(lessons.authoringDetail(lesson).id()).isEqualTo(lesson);
    }

    @Test
    void anIeltsTablePublishesEachTrackOncePerDateWithItsCefrLevel() {
        UUID admin = person("ADMIN");
        SignedIn.as(jdbc, admin, "ADMIN");
        LocalDate day = LocalDate.now(ZoneOffset.UTC).plusYears(3);
        var general = List.of(
                new ConfigureIeltsScoresCommand.Row(SectionType.READING, CertificateVariant.GENERAL, 0, 29,
                        new BigDecimal("5.5")),
                new ConfigureIeltsScoresCommand.Row(SectionType.READING, CertificateVariant.GENERAL, 30, 40,
                        new BigDecimal("7.0")));
        var tables = conversions
                .configureIelts(new ConfigureIeltsScoresCommand(day, "Test fixture only; General Training", general));
        assertThat(tables).anyMatch(r -> r.effectiveFrom().isBefore(day) && r.certificateVariant() == null);
        assertThat(tables.stream().filter(r -> r.effectiveFrom().equals(day)))
                .extracting(r -> r.certificateVariant() + ":" + r.rawScoreFrom() + "-" + r.rawScoreTo())
                .containsExactly("GENERAL:0-29", "GENERAL:30-40");
        assertThat(jdbc.sql("""
                select string_agg(cefr_level, ',' order by raw_score_from) from score_conversions
                 where certificate_type = 'IELTS' and effective_from = :day
                """).param("day", day).query(String.class).single()).isEqualTo("B2,C1");
        assertThatThrownBy(() -> conversions.configureIelts(new ConfigureIeltsScoresCommand(day, "Again", general)))
                .isInstanceOf(ConflictException.class);
        var listening = List
                .of(new ConfigureIeltsScoresCommand.Row(SectionType.LISTENING, null, 0, 40, new BigDecimal("6.0")));
        assertThat(conversions.configureIelts(new ConfigureIeltsScoresCommand(day, "Listening too", listening)))
                .filteredOn(r -> r.effectiveFrom().equals(day)).hasSize(3);
    }

    @Test
    void aConfiguredFullToeicSittingPersistsItsConvertedTotal() {
        UUID admin = person("ADMIN");
        SignedIn.as(jdbc, admin, "ADMIN");
        var rows = new ArrayList<ConfigureToeicScoresCommand.Row>();
        for (var section : List.of(SectionType.LISTENING, SectionType.READING)) {
            rows.add(new ConfigureToeicScoresCommand.Row(section, 0, 99, new BigDecimal("5")));
            rows.add(new ConfigureToeicScoresCommand.Row(section, 100, 100, new BigDecimal("495")));
        }
        conversions.configure(new ConfigureToeicScoresCommand(LocalDate.now(ZoneOffset.UTC),
                "Test fixture only; not a production reference", rows));
        var papers = new ExamFixture(jdbc);
        UUID exam = papers.publishedExam("TOEIC fixture " + admin, admin);
        jdbc.sql("update exams set certificate_type='TOEIC' where id=:id").param("id", exam).update();
        var answers = new ArrayList<SubmitExamAttemptCommand.SubmittedAnswer>();
        int order = 1;
        for (String section : List.of("LISTENING", "READING")) {
            UUID set = papers.questionSet(papers.part(papers.section(exam, order++, section), 1, "Part"), 1);
            for (int i = 1; i <= 100; i++) {
                UUID q = papers.question(set, i, "Question " + i);
                UUID o = papers.option(q, 1, "Correct", true);
                answers.add(new SubmitExamAttemptCommand.SubmittedAnswer(q, List.of(o)));
            }
        }
        UUID learner = person("LEARNER");
        SignedIn.as(jdbc, learner);
        var attempt = exams.start(exam);
        var result = attemptScoring.submit(new SubmitExamAttemptCommand(attempt.id(), answers));
        assertThat(result.convertedScore()).isEqualByComparingTo("990");
        assertThat(attemptScoring.result(attempt.id()).convertedScore()).isEqualByComparingTo("990");
        assertThat(exams.attemptHistory(PageRequest.of(0, 10)).getContent().getFirst().convertedScore())
                .isEqualByComparingTo("990");
    }

    @Test
    void oldIeltsCallbacksCannotReplaceNewerMeasurementsAndExportIncludesPlans() {
        UUID learner = person("LEARNER");
        jdbc.sql(
                "insert into learner_profiles(id,user_id,current_level,target_certificate_type) values(:id,:u,'B1','IELTS')")
                .param("id", UUID.randomUUID()).param("u", learner).update();
        var papers = new ExamFixture(jdbc);
        UUID exam = papers.publishedExam("Placement " + learner, learner);
        // A published paper has a section, and its clock is the paper's.
        papers.section(exam, 1, "READING");
        SignedIn.as(jdbc, learner);
        UUID old = exams.start(exam).id();
        // Both callbacks can refer to one exam attempt; the measurement timestamp still fences the older one.
        Instant now = Instant.now();
        placements.recordIeltsBand(learner, old, "B2", new BigDecimal("6"), now, false);
        placements.recordIeltsBand(learner, old, "C1", new BigDecimal("7"), now.plusSeconds(1), true);
        placements.recordIeltsBand(learner, old, "A2", new BigDecimal("3"), now, true);
        assertThat(jdbc.sql("select current_score from learner_profiles where user_id=:u").param("u", learner)
                .query(BigDecimal.class).single()).isEqualByComparingTo("7");
        assertThat(accounts.exportData()).containsKeys("roadmaps", "roadmapStages", "roadmapItems", "roadmapMilestones",
                "roadmapAdjustments", "answerGradings", "answerReviewAssignments");
    }

    @Test
    void measureWarmHttpReadLatencyThroughSecurityAndRealDatabase() throws Exception {
        UUID admin = person("ADMIN");
        UUID learner = person("LEARNER");
        jdbc.sql(
                "insert into learner_profiles(id,user_id,current_level,target_level,daily_study_minutes) values(gen_random_uuid(),:user,'B1','B2',30)")
                .param("user", learner).update();
        jdbc.sql(
                "insert into users(id,auth_provider_id,email,role,full_name,display_name,onboarding_step) select gen_random_uuid(),gen_random_uuid(),'load-'||gen_random_uuid()::text||'@example.test','LEARNER','Load Fixture','Load Fixture '||n,'COMPLETED' from generate_series(1,5000) n")
                .update();
        UUID lesson = fixture.publishedDictationLesson("Load fixture " + learner, admin);
        UUID sentence = fixture.dictationSentence(lesson, 1, "The train leaves at noon.");
        jdbc.sql(
                "insert into dictation_attempts(id,user_id,dictation_lesson_id,dictation_sentence_id,response,accuracy_percent,correct_word_count,total_word_count,passed,attempted_at) select gen_random_uuid(),:user,:lesson,:sentence,'The train leaves at noon.',100,5,5,true,now()-n*interval '1 hour' from generate_series(1,5000) n")
                .param("user", learner).param("lesson", lesson).param("sentence", sentence).update();
        UUID auth = jdbc.sql("select auth_provider_id from users where id=:id").param("id", admin).query(UUID.class)
                .single();
        UUID learnerAuth = jdbc.sql("select auth_provider_id from users where id=:id").param("id", learner)
                .query(UUID.class).single();
        var mvc = MockMvcBuilders.webAppContextSetup(web).apply(springSecurity()).build();
        for (String path : List.of("/api/user/me/bootstrap", "/api/daily-path", "/api/exams?size=12",
                "/api/admin/users?size=20")) {
            var samples = new ArrayList<Double>();
            boolean privileged = path.startsWith("/api/admin/");
            var authority = new org.springframework.security.core.authority.SimpleGrantedAuthority(
                    privileged ? "ROLE_ADMIN" : "ROLE_LEARNER");
            UUID subject = privileged ? auth : learnerAuth;
            for (int i = 0; i < 45; i++) {
                long start = System.nanoTime();
                mvc.perform(get(path).with(jwt().jwt(b -> b.subject(subject.toString())).authorities(authority)))
                        .andExpect(status().isOk());
                if (i >= 5)
                    samples.add((System.nanoTime() - start) / 1_000_000.0);
            }
            samples.sort(Comparator.naturalOrder());
            System.out.printf(Locale.ROOT, "LATENCY_LOCAL endpoint=%s samples=%d p50_ms=%.2f p95_ms=%.2f max_ms=%.2f%n",
                    path, samples.size(), samples.get(19), samples.get(37), samples.getLast());
        }
    }
}
