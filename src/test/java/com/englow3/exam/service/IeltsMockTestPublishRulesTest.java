package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import com.englow3.exam.dto.command.ApproveExamCommand;
import com.englow3.exam.dto.command.SubmitExamForReviewCommand;
import com.englow3.exam.dto.request.CreateExamRequest;
import com.englow3.exam.dto.request.SaveAuthoringRequest;
import com.englow3.exam.dto.request.UpdateExamContentRequest.PartRequest;
import com.englow3.exam.dto.request.UpdateExamContentRequest.QuestionRequest;
import com.englow3.exam.dto.request.UpdateExamContentRequest.QuestionSetRequest;
import com.englow3.exam.dto.request.UpdateExamContentRequest.SectionRequest;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamStatus;
import com.englow3.exam.entity.Question;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.helper.ExamBlueprint;
import com.englow3.exam.query.ExamBlueprintQuery;
import com.englow3.exam.query.ExamBlueprintQuery.Part;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.repository.FullTestRepository;
import com.englow3.exam.repository.QuestionRepository;
import com.englow3.exam.service.impl.ExamReviewServiceImpl;
import com.englow3.shared.error.ConflictException;
import com.englow3.user.api.UserDirectory;

import jakarta.validation.Validation;
import tools.jackson.databind.json.JsonMapper;

/**
 * The four-skill IELTS mock test scripts/load_ielts_trial.py builds (D-EXAM-1 step 4) against the real publish rules:
 * the authoring contract, the entity's question rules, {@code ExamBlueprint.validate} and the submit-for-review and
 * approve path of {@code ExamReviewServiceImpl}, with the repositories mocked from the payload itself.
 * <p>
 * {@code ielts/academic-trial-mock-test-1.json} is the trial paper in the shape the shared builder
 * (ai_service/app/generation/ielts/build.py) produces; ai_service/tests/test_ielts_build.py keeps the two shapes
 * together. It is the payload of the draft the script creates: before the media are uploaded, so it has no audio or
 * chart key; {@link #blueprintParts} counts the Listening audio the script attaches before it submits.
 */
class IeltsMockTestPublishRulesTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneOffset.UTC);
    private static final int LISTENING_AND_READING = 1920 + 3600;

    private final ExamRepository examRepo = mock(ExamRepository.class);
    private final QuestionRepository questionRepo = mock(QuestionRepository.class);
    private final ExamBlueprintQuery blueprint = mock(ExamBlueprintQuery.class);
    private final ExamReviewService service = new ExamReviewServiceImpl(examRepo, questionRepo,
            mock(UserDirectory.class), CLOCK, mock(FullTestRepository.class), blueprint);

    private SaveAuthoringRequest request;

    @BeforeEach
    void theMergedPayload() throws Exception {
        try (InputStream in = new ClassPathResource("ielts/academic-trial-mock-test-1.json").getInputStream()) {
            request = JsonMapper.builder().build().readValue(in, SaveAuthoringRequest.class);
        }
    }

    private List<SectionRequest> sections() {
        return request.content().sections();
    }

    private static List<QuestionRequest> questionsOf(SectionRequest section) {
        return section.parts().stream().flatMap(p -> p.questionSets().stream()).flatMap(qs -> qs.questions().stream())
                .toList();
    }

    private static boolean filled(String text) {
        return text != null && !text.isEmpty();
    }

    /** What {@code ExamBlueprintQuery.load} reports for the payload, part by part in paper order. */
    private List<Part> blueprintParts() {
        List<Part> parts = new ArrayList<>();
        for (SectionRequest section : sections()) {
            UUID sectionId = UUID.randomUUID();
            for (PartRequest part : section.parts()) {
                List<QuestionRequest> questions = part.questionSets().stream().flatMap(qs -> qs.questions().stream())
                        .toList();
                boolean audio = section.sectionType() == SectionType.LISTENING || filled(part.audioObjectKey())
                        || part.questionSets().stream().allMatch(qs -> filled(qs.audioObjectKey()));
                boolean text = !part.questionSets().isEmpty()
                        && part.questionSets().stream().allMatch(qs -> filled(part.content()) || filled(qs.content()));
                parts.add(new Part(sectionId, section.sectionType().name(),
                        section.timeLimitSeconds() == null ? 0 : section.timeLimitSeconds(), part.orderNo(),
                        questions.size(),
                        questions.stream().map(QuestionRequest::maxRawScore).reduce(BigDecimal.ZERO, BigDecimal::add),
                        audio, text,
                        !questions.isEmpty()
                                && questions.stream().allMatch(q -> q.questionType() == QuestionType.SINGLE_CHOICE),
                        questions.stream().filter(q -> q.taskType() != null).map(q -> q.taskType().name()).toList()));
            }
        }
        return parts;
    }

    /** The paper the way the database would hold it, as the review service reads it. */
    private Exam draftHeldByTheRepositories(CreateExamRequest metadata) {
        Exam exam = Exam.draft(metadata.title(), metadata.description(), metadata.examType(),
                metadata.certificateType(), metadata.certificateVariant(), metadata.targetLevel(),
                metadata.durationSeconds(), metadata.maxRawScore(), metadata.passScore(), UUID.randomUUID());
        if (metadata.submissionWindowSeconds() != null) {
            exam.allowSittingsOver(metadata.submissionWindowSeconds());
        }
        UUID id = exam.getId();
        when(examRepo.findById(id)).thenReturn(Optional.of(exam));
        when(examRepo.countSections(id)).thenReturn((long) sections().size());
        when(examRepo.countQuestions(id)).thenReturn(sections().stream().mapToLong(s -> questionsOf(s).size()).sum());
        when(examRepo.sumSectionScores(id)).thenReturn(
                sections().stream().map(SectionRequest::maxRawScore).reduce(BigDecimal.ZERO, BigDecimal::add));
        List<SectionRequest> productive = sections().stream()
                .filter(s -> s.sectionType() == SectionType.WRITING || s.sectionType() == SectionType.SPEAKING)
                .toList();
        when(examRepo.countProductiveSections(id)).thenReturn((long) productive.size());
        when(examRepo.findProductiveSectionTypesWithoutClock(id))
                .thenReturn(productive.stream().filter(s -> s.timeLimitSeconds() == null || s.timeLimitSeconds() <= 0)
                        .map(SectionRequest::sectionType).toList());
        when(examRepo.findSectionOrderNosOffTheirScale(id)).thenReturn(sections()
                .stream().filter(
                        s -> s.maxRawScore()
                                .compareTo(questionsOf(s).stream().map(QuestionRequest::maxRawScore)
                                        .reduce(BigDecimal.ZERO, BigDecimal::add)) != 0)
                .map(SectionRequest::orderNo).toList());
        // A written or spoken question is incomplete without its task type; the choice questions' key is the
        // integration tests' business (IeltsTrialPaperIntegrationTest), not this payload's.
        when(questionRepo.findIncompleteQuestionOrderNos(id))
                .thenReturn(sections().stream().flatMap(s -> questionsOf(s).stream())
                        .filter(q -> q.questionType().isProductive() && q.taskType() == null)
                        .map(QuestionRequest::orderNo).toList());
        when(blueprint.load(any())).thenReturn(blueprintParts());
        return exam;
    }

    @Test
    void thePayloadIsAValidAuthoringRequest() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(request)).isEmpty();
        }
        assertThat(request.metadata().submissionWindowSeconds()).isEqualTo(7 * 24 * 3600);
    }

    @Test
    void everyQuestionPassesTheEntitiesOwnRules() {
        for (SectionRequest section : sections()) {
            for (QuestionRequest q : questionsOf(section)) {
                assertThatCode(() -> Question.create(UUID.randomUUID(), q.questionType(), q.content(),
                        q.difficultyLevel(), q.skillType(), q.questionCategory(), q.orderNo(), q.maxRawScore(),
                        q.explanation(), q.sourceQuestionId(), q.rubricNotes(), q.sampleAnswer(), q.minimumWords(),
                        q.taskType())).doesNotThrowAnyException();
            }
        }
    }

    @Test
    void theBlueprintAcceptsTheFourSectionPaper() {
        CreateExamRequest metadata = request.metadata();

        assertThat(metadata.certificateType()).isEqualTo(CertificateType.IELTS);
        assertThat(metadata.durationSeconds()).isEqualTo(LISTENING_AND_READING + 3600 + 840);
        assertThatCode(
                () -> ExamBlueprint.validate(metadata.certificateType(), metadata.durationSeconds(), blueprintParts()))
                        .doesNotThrowAnyException();
    }

    @Test
    void theReviewServiceSendsItForReviewAndAnAdministratorApprovesIt() {
        Exam exam = draftHeldByTheRepositories(request.metadata());

        assertThat(service.submitForReview(new SubmitExamForReviewCommand(exam.getId())).status())
                .isEqualTo(ExamStatus.PENDING_REVIEW);
        assertThat(service.approve(new ApproveExamCommand(exam.getId())).status()).isEqualTo(ExamStatus.PUBLISHED);
    }

    /** The duration is the sum of the distinct section clocks: the Listening and Reading figure alone is refused. */
    @Test
    void aDurationThatLeavesOutWritingAndSpeakingIsRefusedByTheBlueprint() {
        CreateExamRequest m = request.metadata();
        Exam exam = draftHeldByTheRepositories(new CreateExamRequest(m.title(), m.description(), m.examType(),
                m.certificateType(), m.certificateVariant(), m.targetLevel(), LISTENING_AND_READING, m.maxRawScore(),
                m.passScore(), m.submissionWindowSeconds()));

        assertThatThrownBy(() -> service.submitForReview(new SubmitExamForReviewCommand(exam.getId())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("EXAM_BLUEPRINT_INVALID");
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.DRAFT);
    }

    /** The submission window is what lets the loader's paper through: without it Writing and Speaking are refused. */
    @Test
    void thePaperWithoutItsSubmissionWindowIsRefused() {
        CreateExamRequest m = request.metadata();
        Exam exam = draftHeldByTheRepositories(new CreateExamRequest(m.title(), m.description(), m.examType(),
                m.certificateType(), m.certificateVariant(), m.targetLevel(), m.durationSeconds(), m.maxRawScore(),
                m.passScore(), null));

        assertThatThrownBy(() -> service.submitForReview(new SubmitExamForReviewCommand(exam.getId())))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("EXAM_PRODUCTIVE_NEEDS_WINDOW");
    }

    @Test
    void theSectionMaximaAddUpToThePaperMaximum() {
        BigDecimal total = sections().stream().map(SectionRequest::maxRawScore).reduce(BigDecimal.ZERO,
                BigDecimal::add);

        assertThat(total).isEqualByComparingTo(request.metadata().maxRawScore()).isEqualByComparingTo("140");
        assertThat(sections().stream().map(SectionRequest::sectionType).toList()).containsExactly(SectionType.LISTENING,
                SectionType.READING, SectionType.WRITING, SectionType.SPEAKING);
        QuestionSetRequest task1Set = sections().get(2).parts().get(0).questionSets().get(0);
        assertThat(task1Set.questions()).hasSize(1);
    }
}
