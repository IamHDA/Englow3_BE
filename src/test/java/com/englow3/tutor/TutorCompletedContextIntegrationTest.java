package com.englow3.tutor;

import static org.assertj.core.api.Assertions.*;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.util.ReflectionTestUtils;
import com.englow3.support.*;
import com.englow3.exam.api.SubmittedExamContextReader;
import com.englow3.exam.service.ExamAttemptService;
import com.englow3.exam.service.ExamAttemptScoringService;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.tutor.service.TutorAccessService;
import com.englow3.tutor.dto.command.SendTutorMessageCommand;

class TutorCompletedContextIntegrationTest extends PostgresIntegrationTest {
    @Autowired
    JdbcClient jdbc;
    @Autowired
    ExamAttemptScoringService attemptScoring;
    @Autowired
    SubmittedExamContextReader examContext;
    @Autowired
    ExamAttemptService exams;
    @Autowired
    TutorAccessService access;

    @AfterEach
    void cleanup() {
        ReflectionTestUtils.setField(access, "enabled", false);
        SignedIn.out();
    }

    @Test
    void examContextChecksCompletionOwnershipAndSelectedQuestionBeforeKeysAreRead() {
        var learner = new LearnerFixture(jdbc);
        UUID user = learner.learner();
        SignedIn.as(jdbc, user);
        var fixture = new ExamFixture(jdbc);
        UUID exam = fixture.publishedExam("Synthetic review", user);
        UUID section = fixture.section(exam, 1, "READING"), part = fixture.part(section, 1, "Reading"),
                set = fixture.questionSet(part, 1);
        UUID question = fixture.question(set, 1, "She ___ here since 2020."),
                right = fixture.option(question, 1, "has lived", true);
        fixture.option(question, 2, "live", false);
        jdbc.sql(
                "update question_sets set content='She moved here in 2020 and still lives here.',audio_object_key='PRIVATE_EXAM_AUDIO' where id=:id")
                .param("id", set).update();
        var attempt = exams.start(exam);
        assertThatThrownBy(() -> examContext.read(attempt.id(), question)).hasMessageContaining("not been scored");
        attemptScoring.submit(new SubmitExamAttemptCommand(attempt.id(),
                List.of(new SubmitExamAttemptCommand.SubmittedAnswer(question, List.of(right)))));
        assertThat(examContext.read(attempt.id(), question).correctAnswers()).contains("has lived");
        assertThat(examContext.read(attempt.id(), question).awardedRawScore()).isEqualByComparingTo("1");
        assertThat(examContext.read(attempt.id(), question).passage()).contains("2020");
        assertThat(examContext.read(attempt.id(), question).audioNotIncluded()).isTrue();
        assertThat(examContext.read(attempt.id(), question).toString()).doesNotContain("PRIVATE_EXAM_AUDIO");
        assertThatThrownBy(() -> examContext.read(attempt.id(), UUID.randomUUID())).hasMessageContaining("not in this");
        SignedIn.as(jdbc, learner.learner());
        assertThatThrownBy(() -> examContext.read(attempt.id(), question)).hasMessageContaining("not found");
    }
}
