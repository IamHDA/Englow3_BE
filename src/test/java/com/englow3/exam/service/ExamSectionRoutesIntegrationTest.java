package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.englow3.exam.api.SubmittedExamContextReader;
import com.englow3.exam.dto.command.SaveExamDraftCommand;
import com.englow3.exam.dto.command.StartExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.dto.result.RecordingTicketResult;
import com.englow3.exam.dto.result.SectionSittingResult;
import com.englow3.exam.entity.AnswerGradingStatus;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.SectionType;
import com.englow3.grading.dto.command.MarkGradingCommand;
import com.englow3.grading.service.AnswerGradingService;
import com.englow3.shared.error.DomainException;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.shared.storage.ObjectStorageClient.StoredObjectMetadata;
import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.support.SignedIn;

import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * A Writing + Speaking sitting through the learner's section services against a real database and the real grading
 * module: read, per-section drafts, a recording ticketed, uploaded and sealed, both sections handed in, marked, and
 * read back with the report. Object storage is an in-memory bucket.
 */
class ExamSectionRoutesIntegrationTest extends PostgresIntegrationTest {

    private static final String WRITING_REPORT = """
            {"criteria":[{"key":"TASK_RESPONSE","score":7,"feedback":"a"},
            {"key":"COHERENCE_COHESION","score":7,"feedback":"b"},
            {"key":"LEXICAL_RESOURCE","score":7,"feedback":"c"},
            {"key":"GRAMMATICAL_RANGE","score":7,"feedback":"d"}],
            "summary":"Clear position","strengths":[],"improvements":[]}
            """;
    private static final String SPEAKING_REPORT = """
            {"criteria":[{"key":"FLUENCY_COHERENCE","score":6,"feedback":"a"},
            {"key":"LEXICAL_RESOURCE","score":6,"feedback":"b"},
            {"key":"GRAMMATICAL_RANGE","score":6,"feedback":"c"},
            {"key":"PRONUNCIATION","score":6,"feedback":"d"}],
            "summary":"Fluent enough","strengths":[],"improvements":[]}
            """;

    @Autowired
    private ExamAttemptService attempts;
    @Autowired
    private ExamAttemptDraftService attemptDrafts;

    @Autowired
    private ExamAttemptSectionService sections;

    @Autowired
    private ExamRecordingService recordings;

    @Autowired
    private AnswerGradingService grading;

    @Autowired
    private SubmittedExamContextReader contexts;

    @Autowired
    private JdbcClient jdbc;

    @MockitoBean
    private ObjectStorageClient storage;

    private final Map<String, byte[]> bucket = new HashMap<>();
    private UUID author;
    private UUID learner;
    private UUID examId;
    private UUID essayQuestion;
    private UUID spokenQuestion;
    private UUID attemptId;

    @BeforeEach
    void aWritingAndSpeakingPaperTheLearnerHasStarted() throws Exception {
        LearnerFixture learners = new LearnerFixture(jdbc);
        author = learners.staff("Author");
        learner = learners.learner();
        ExamFixture exams = new ExamFixture(jdbc);
        examId = exams.publishedExam("Sections " + UUID.randomUUID(), author);
        jdbc.sql("update exams set submission_window_seconds = 604800 where id = :id").param("id", examId).update();
        UUID writing = exams.section(examId, 1, "WRITING");
        UUID speaking = exams.section(examId, 2, "SPEAKING");
        UUID task = exams.questionSet(exams.part(writing, 1, "Task 2"), 1);
        UUID partTwo = exams.questionSet(exams.part(speaking, 1, "Part 2"), 1);
        essayQuestion = UUID.randomUUID();
        jdbc.sql("""
                insert into questions (id, question_set_id, question_type, content, difficulty_level, skill_type,
                                       order_no, max_raw_score, explanation, rubric_notes, minimum_words, task_type)
                values (:id, :set, 'WRITTEN_RESPONSE', 'Discuss both views', 'MEDIUM', 'WRITING', 1, 10, 'None',
                        'Band 7 needs a position', 250, 'TASK_2')
                """).param("id", essayQuestion).param("set", task).update();
        spokenQuestion = UUID.randomUUID();
        jdbc.sql("""
                insert into questions (id, question_set_id, question_type, content, difficulty_level, skill_type,
                                       order_no, max_raw_score, explanation, rubric_notes, task_type)
                values (:id, :set, 'SPOKEN_RESPONSE', 'Describe a place', 'MEDIUM', 'SPEAKING', 1, 10, 'None',
                        'Fluency notes', 'PART_2')
                """).param("id", spokenQuestion).param("set", partTwo).update();

        SignedIn.as(jdbc, learner);
        attemptId = attempts.start(StartExamAttemptCommand.full(examId)).id();

        // An in-memory bucket behind the storage client.
        doAnswer(call -> {
            String key = call.getArgument(1);
            if (!bucket.containsKey(key)) {
                throw S3Exception.builder().statusCode(404).message("no such key").build();
            }
            return new StoredObjectMetadata(bucket.get(key).length, "audio/wav");
        }).when(storage).metadata(anyString(), anyString());
        doAnswer(call -> {
            bucket.put(call.getArgument(2), bucket.get((String) call.getArgument(1)));
            return null;
        }).when(storage).copy(anyString(), anyString(), anyString());
        doAnswer(call -> bucket.get((String) call.getArgument(1))).when(storage).download(anyString(), anyString());
        doAnswer(call -> bucket.remove((String) call.getArgument(1))).when(storage).delete(anyString(), anyString());
        when(storage.presignPut(anyString(), anyString(), anyString(), anyLong(), any()))
                .thenReturn(URI.create("https://storage.example/put").toURL());
        when(storage.presignGet(anyString(), anyString(), any()))
                .thenReturn(URI.create("https://storage.example/get").toURL());
    }

    @AfterEach
    void signOut() {
        SignedIn.out();
    }

    private static byte[] wav(int seconds) {
        var b = ByteBuffer.allocate(44 + seconds * 32000).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(b.capacity() - 8)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII));
        b.putInt(16).putShort((short) 1).putShort((short) 1).putInt(16000).putInt(32000).putShort((short) 2)
                .putShort((short) 16);
        b.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(seconds * 32000);
        return b.array();
    }

    private String uploadKey() {
        return "exam-recordings/%s/%s/upload.wav".formatted(attemptId, spokenQuestion);
    }

    private String sealedKey() {
        return "exam-recordings/%s/%s/answer.wav".formatted(attemptId, spokenQuestion);
    }

    private SectionSittingResult.SectionState state(SectionSittingResult sitting, SectionType type) {
        return sitting.sections().stream().filter(section -> section.type() == type).findFirst().orElseThrow();
    }

    private long count(String sql) {
        return jdbc.sql(sql).param("id", attemptId).query(Long.class).single();
    }

    @Test
    void aWritingAndSpeakingSittingFromFirstReadToMarkedResult() {
        SectionSittingResult first = sections.inspect(attemptId);
        assertThat(first.sectioned()).isTrue();
        assertThat(first.sections()).extracting(SectionSittingResult.SectionState::type)
                .containsExactly(SectionType.WRITING, SectionType.SPEAKING);
        assertThat(first.sections()).extracting(SectionSittingResult.SectionState::status)
                .containsOnly(AttemptSectionStatus.NOT_STARTED);
        assertThat(first.sections()).allSatisfy(section -> assertThat(section.id()).isNotNull());
        assertThat(first.draftVersion()).isZero();
        assertThat(first.estimated()).isTrue();
        assertThat(first.gradingDeadlineAt()).isEqualTo(first.deadlineAt().plus(java.time.Duration.ofDays(7)));

        // Each section saves on its own, so the second save leaves the first section's text where it was.
        sections.openSection(attemptId, SectionType.WRITING);
        SectionSittingResult afterText = sections.saveDraft(new SaveExamDraftCommand(attemptId, 0,
                List.of(new SubmittedAnswer(essayQuestion, List.of(), "My essay"))), SectionType.WRITING);
        assertThat(afterText.draftVersion()).isEqualTo(1);
        // A full sitting runs one clock at a time, so Writing is handed in before Speaking opens.
        SectionSittingResult writingIn = sections.submitSection(new SubmitExamAttemptCommand(attemptId,
                List.of(new SubmittedAnswer(essayQuestion, List.of(), "My essay"))), SectionType.WRITING);
        assertThat(state(writingIn, SectionType.WRITING).status()).isEqualTo(AttemptSectionStatus.SUBMITTED);

        sections.openSection(attemptId, SectionType.SPEAKING);
        RecordingTicketResult ticket = recordings.issueTicket(attemptId, spokenQuestion, 44 + 5 * 32_000);
        assertThat(ticket.uploadId()).isEqualTo(spokenQuestion);
        assertThat(ticket.maximumSeconds()).isEqualTo(120);
        assertThat(ticket.contentType()).isEqualTo("audio/wav");
        bucket.put(uploadKey(), wav(5)); // the browser's PUT
        recordings.seal(attemptId, spokenQuestion);
        recordings.seal(attemptId, spokenQuestion); // 204 again
        assertThat(bucket).containsKey(sealedKey()).doesNotContainKey(uploadKey());

        SectionSittingResult afterAudio = sections.saveDraft(
                new SaveExamDraftCommand(attemptId, 1,
                        List.of(new SubmittedAnswer(spokenQuestion, List.of(), null, spokenQuestion))),
                SectionType.SPEAKING);
        assertThat(afterAudio.draftVersion()).isEqualTo(2);
        assertThat(afterAudio.draftAnswers()).extracting(SubmittedAnswer::questionId)
                .containsExactlyInAnyOrder(essayQuestion, spokenQuestion);
        assertThat(afterAudio.draftAnswers()).filteredOn(answer -> answer.questionId().equals(essayQuestion))
                .singleElement().satisfies(answer -> assertThat(answer.textAnswer()).isEqualTo("My essay"));
        assertThatThrownBy(
                () -> sections.saveDraft(new SaveExamDraftCommand(attemptId, 1, List.of()), SectionType.SPEAKING))
                        .satisfies(failure -> assertThat(((DomainException) failure).getCode())
                                .isEqualTo("CONTENT_CHANGED"));

        // The whole-attempt draft route can no longer wipe either section.
        assertThatThrownBy(() -> attemptDrafts.saveDraft(new SaveExamDraftCommand(attemptId, 2, List.of()))).satisfies(
                failure -> assertThat(((DomainException) failure).getCode()).isEqualTo("DRAFT_SAVED_PER_SECTION"));

        SectionSittingResult speakingIn = sections.submitSection(
                new SubmitExamAttemptCommand(attemptId,
                        List.of(new SubmittedAnswer(spokenQuestion, List.of(), null, spokenQuestion))),
                SectionType.SPEAKING);
        assertThat(speakingIn.status()).isEqualTo(ExamAttemptStatus.AWAITING_GRADES);
        assertThat(speakingIn.answers()).hasSize(2).allSatisfy(answer -> {
            assertThat(answer.gradingStatus()).isEqualTo(AnswerGradingStatus.AWAITING_GRADE);
            assertThat(answer.report()).isNull();
        });
        assertThat(speakingIn.answers()).filteredOn(answer -> answer.questionId().equals(spokenQuestion))
                .singleElement()
                .satisfies(answer -> assertThat(answer.audioUrl()).isEqualTo("https://storage.example/get"));
        assertThat(jdbc.sql("select audio_object_key from attempt_answers where question_id = :q")
                .param("q", spokenQuestion).query(String.class).single()).isEqualTo(sealedKey());

        UUID essayAnswer = jdbc.sql("select id from attempt_answers where question_id = :q").param("q", essayQuestion)
                .query(UUID.class).single();
        UUID spokenAnswer = jdbc.sql("select id from attempt_answers where question_id = :q").param("q", spokenQuestion)
                .query(UUID.class).single();
        SignedIn.as(jdbc, author, "STAFF");
        grading.markByReviewer(new MarkGradingCommand(essayAnswer, 1, author, WRITING_REPORT, null, "Clear"));
        grading.markByReviewer(new MarkGradingCommand(spokenAnswer, 1, author, SPEAKING_REPORT, "I went", "Fluent"));
        SignedIn.as(jdbc, learner);

        SectionSittingResult marked = sections.inspect(attemptId);
        assertThat(marked.status()).isEqualTo(ExamAttemptStatus.SCORED);
        assertThat(marked.estimated()).isFalse();
        assertThat(marked.answers()).allSatisfy(answer -> {
            assertThat(answer.gradingStatus()).isEqualTo(AnswerGradingStatus.GRADED);
            assertThat(answer.report()).contains("summary");
            assertThat(answer.rawScore()).isPositive();
        });
        assertThat(marked.answers()).filteredOn(answer -> answer.questionId().equals(essayQuestion)).singleElement()
                .satisfies(answer -> assertThat(answer.report()).contains("Clear position"));
        assertThat(state(marked, SectionType.WRITING).rawScore()).isPositive();

        // The tutor's context for a marked Writing or Speaking answer is what was written or said and its marking.
        var writtenContext = contexts.read(attemptId, essayQuestion);
        assertThat(writtenContext.selectedAnswers()).isEqualTo("My essay");
        assertThat(writtenContext.explanation()).contains("Clear position", "TASK_RESPONSE: a");
        assertThat(writtenContext.audioNotIncluded()).isFalse();
        var spokenContext = contexts.read(attemptId, spokenQuestion);
        assertThat(spokenContext.selectedAnswers()).isEqualTo("I went");
        assertThat(spokenContext.explanation()).contains("Fluent enough", "PRONUNCIATION: d");
        assertThat(spokenContext.audioNotIncluded()).isTrue();
        assertThat(spokenContext.toString()).doesNotContain(sealedKey());
    }

    @Test
    void readingTheSittingChangesNothingEvenWhenASectionsClockRanOut() {
        sections.openSection(attemptId, SectionType.WRITING);
        sections.saveDraft(new SaveExamDraftCommand(attemptId, 0,
                List.of(new SubmittedAnswer(essayQuestion, List.of(), "Half an essay"))), SectionType.WRITING);
        jdbc.sql("""
                update attempt_section_results
                   set started_at = now() - interval '3 hours', expires_at = now() - interval '2 hours'
                 where exam_attempt_id = :id and section_type = 'WRITING'
                """).param("id", attemptId).update();
        String before = attemptRow();

        SectionSittingResult sitting = sections.inspect(attemptId);

        assertThat(state(sitting, SectionType.WRITING).status()).isEqualTo(AttemptSectionStatus.IN_PROGRESS);
        assertThat(sitting.status()).isEqualTo(ExamAttemptStatus.IN_PROGRESS);
        assertThat(count("select count(*) from attempt_answers where exam_attempt_id = :id")).isZero();
        assertThat(count("""
                select count(*) from answer_gradings g join attempt_answers a on a.id = g.answer_id
                 where a.exam_attempt_id = :id
                """)).isZero();
        assertThat(attemptRow()).isEqualTo(before);
        // And the draft is shut for a section whose time is up, though the sweep has not closed it yet.
        assertThatThrownBy(() -> sections.saveDraft(new SaveExamDraftCommand(attemptId, 1,
                List.of(new SubmittedAnswer(essayQuestion, List.of(), "Too late"))), SectionType.WRITING)).satisfies(
                        failure -> assertThat(((DomainException) failure).getCode()).isEqualTo("SECTION_EXPIRED"));
    }

    /** The whole attempt row as text: unchanged text means no column was written. */
    private String attemptRow() {
        return jdbc.sql("select row_to_json(a)::text from exam_attempts a where id = :id").param("id", attemptId)
                .query(String.class).single();
    }
}
